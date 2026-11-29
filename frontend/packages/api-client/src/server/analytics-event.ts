import { errorEnvelope } from '../envelope';
import { resolveClientIp, setClientIp } from './client-ip';
import { readCookie, readRefreshCookie } from './cookies';
import { forwardHeaders, isSameOrigin, relay, type ProxyOptions } from './proxy';
import { joinUrl } from './url';

/** 방문 분석 수집 경로(BE #226). 요청 주소가 아니라 이 값으로만 보낸다 — 열린 중계가 되지 않게 */
export const ANALYTICS_EVENTS_PATH = '/api/v1/analytics/events';
/** 이벤트 본문 상한. 게이트웨이 · BE 와 같은 1KiB 다(`backend/docs/visit-analytics.md`) — 넘으면 게이트웨이로 보내지 않는다 */
export const ANALYTICS_EVENT_MAX_BYTES = 1024;
// beacon 은 Blob 의 text/plain(UTF-8), fetch 대체 경로는 application/json 으로 보낸다. 그 밖은 BE 도 415 다
const ACCEPTED_MEDIA_TYPES = new Set(['application/json', 'text/plain']);

export type AnalyticsEventHandlerOptions = ProxyOptions & {
  /**
   * 수집을 켰는가(스토어프론트 런타임 env `VISIT_ANALYTICS_ENABLED`, 기본 꺼짐). 꺼져 있으면 게이트웨이를 부르지 않고 204 다
   * — 개인정보처리방침 · 운영 동의 정책을 확인하기 전에 이벤트가 BE 로 가지 않게 한다. 빠뜨리지 않도록 필수로 받는다.
   */
  enabled: boolean;
};

/**
 * 브라우저 → Next → 게이트웨이 방문 분석 이벤트 중계(`POST /api/v1/analytics/events`, #227). 일반 프록시와 같은 원칙
 * (같은 출처만 · 클라이언트 IP 덮어쓰기 · Cookie 미전달 · access 쿠키 → Bearer · Set-Cookie 버림)에 이 경로만의 규칙을 더한다.
 *
 * - **User-Agent 를 넘긴다** — BE 가 알려진 크롤러를 거르는 데 쓴다. 일반 프록시는 넘기지 않는다(다른 API 에 실을 이유가 없다).
 * - 본문은 `application/json` · `text/plain` 만, 압축 없이, 1KiB 까지 받는다. 넘으면 게이트웨이를 부르지 않고 413 · 415,
 *   읽다 끊기면 400 이다.
 * - **회원 조회를 비회원 조회로 바꿔 보내지 않는다.** BE 는 회원 요청의 access 토큰으로 운영자 계정 조회를 거른다(visit-analytics.md).
 *   토큰 없이 보내면 그 거르기가 빠져 운영자 조회가 섞일 수 있다. 그래서 아래 둘은 **게이트웨이를 부르지 않고 204 로 끝낸다**
 *   (그 조회 하나를 잃는 쪽을 택한다 — 수집은 정확한 집계보다 섞이지 않는 쪽이 중요하다):
 *   - access 쿠키 없이 refresh 쿠키만 있다(access 만료) — 재발급하지 않는다. 수집은 permitAll 이고 beacon 은 재발급 · 새 쿠키를 받을 흐름이 아니다.
 *   - 토큰을 붙였는데 게이트웨이가 401 을 줬다(만료 · 폐기) — 토큰 없이 다시 보내지 않는다.
 *   두 쿠키가 다 없는 요청만 비회원으로 보낸다.
 * - 응답은 상태 그대로 중계한다(204 는 본문 없이). 연결 실패는 BFF_002 503 이다.
 * - POST 만 받는다 — route 가 POST 만 내보내므로 다른 메서드는 Next 가 405 로 답한다.
 * - `enabled` 가 false(수집 꺼짐 — 앱 런타임 플래그)면 아무것도 보지 않고 게이트웨이를 부르지 않은 채 204 다.
 */
export function createAnalyticsEventHandler(
  options: AnalyticsEventHandlerOptions,
): (request: Request) => Promise<Response> {
  const fetchImpl = options.fetch ?? fetch;
  const target = joinUrl(options.gatewayUrl, ANALYTICS_EVENTS_PATH);

  return async (request) => {
    if (!options.enabled) return dropped();
    if (!isSameOrigin(request, new URL(request.url))) {
      return Response.json(errorEnvelope('BFF_003', '허용되지 않은 요청입니다.'), { status: 403 });
    }
    if (!isAcceptedContent(request.headers)) {
      return Response.json(errorEnvelope('BFF_004', '지원하지 않는 요청 형식입니다.'), {
        status: 415,
      });
    }
    const body = await readLimitedBody(request, ANALYTICS_EVENT_MAX_BYTES);
    if (body === 'tooLarge') {
      return Response.json(errorEnvelope('BFF_005', '요청 본문이 너무 큽니다.'), { status: 413 });
    }
    if (body === 'unreadable') {
      return Response.json(errorEnvelope('BFF_006', '요청 본문을 읽지 못했습니다.'), {
        status: 400,
      });
    }

    const cookieHeader = request.headers.get('cookie');
    const accessToken = readCookie(cookieHeader, options.cookies.accessName);
    // 로그인한 회원인데 지금 실을 토큰이 없다 — 비회원으로 보내지 않는다(위 주석)
    if (!accessToken && readRefreshCookie(cookieHeader, options.cookies)) return dropped();

    try {
      const upstream = await fetchImpl(target, {
        method: 'POST',
        headers: analyticsHeaders(
          request.headers,
          accessToken,
          resolveClientIp(request, options.clientIpHeader),
        ),
        body,
        redirect: 'manual',
        cache: 'no-store',
      });
      if (upstream.status === 204 || (upstream.status === 401 && accessToken)) {
        await upstream.body?.cancel();
        return dropped();
      }
      return relay(upstream, []);
    } catch {
      return Response.json(
        errorEnvelope('BFF_002', '서비스에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.'),
        { status: 503 },
      );
    }
  };
}

/**
 * 게이트웨이행 헤더 — 일반 프록시 헤더(Content-Type · Accept · Accept-Language, Bearer) + User-Agent, X-Forwarded-For 는 클라이언트 IP 한 값.
 * Cookie · 브라우저가 보낸 Authorization · X-Forwarded-For 는 싣지 않는다.
 */
export function analyticsHeaders(
  source: Headers,
  accessToken: string | null,
  clientIp: string | null,
): Headers {
  const headers = forwardHeaders(source, accessToken);
  const userAgent = source.get('user-agent');
  if (userAgent !== null) headers.set('user-agent', userAgent);
  return setClientIp(headers, clientIp);
}

/** 미디어 타입이 json · text/plain 이고 본문 압축(Content-Encoding)이 없을 때만 받는다 — 압축 본문을 그대로 넘기면 BE 가 다르게 읽는다 */
export function isAcceptedContent(headers: Headers): boolean {
  const mediaType = headers.get('content-type')?.split(';')[0]?.trim().toLowerCase() ?? '';
  const encoding = headers.get('content-encoding')?.trim().toLowerCase();
  return ACCEPTED_MEDIA_TYPES.has(mediaType) && (!encoding || encoding === 'identity');
}

/** 수집 경로가 이벤트를 받았지만 게이트웨이로 보내지 않을 때 — 정상 처리와 같은 204 다(브라우저는 응답을 보지 않는다) */
function dropped(): Response {
  return new Response(null, { status: 204 });
}

/**
 * 본문을 `maxBytes` 까지만 읽는다. Content-Length 가 넘거나 읽다가 넘으면 `tooLarge` — 큰 본문을 메모리에 다 모으지 않는다.
 * 읽다가 끊기면(연결 끊김 등) `unreadable`. 본문이 없으면 빈 버퍼다(BE 가 400 으로 답한다).
 */
export async function readLimitedBody(
  request: Request,
  maxBytes: number,
): Promise<ArrayBuffer | 'tooLarge' | 'unreadable'> {
  const declared = Number(request.headers.get('content-length'));
  if (Number.isFinite(declared) && declared > maxBytes) return 'tooLarge';
  if (!request.body) return new ArrayBuffer(0);

  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel().catch(() => undefined);
        return 'tooLarge';
      }
      chunks.push(value);
    }
  } catch {
    return 'unreadable';
  }
  const merged = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return merged.buffer;
}
