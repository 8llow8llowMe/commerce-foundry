import { errorEnvelope } from '../envelope';
import { resolveClientIp, setClientIp } from './client-ip';
import { relay } from './proxy';
import { joinUrl } from './url';

export type AnonymousGetProxyOptions = {
  gatewayUrl: string;
  fetch?: typeof fetch;
  /** 클라이언트 IP 를 읽을 헤더. 생략하면 `x-real-ip`, null 이면 넘기지 않는다(`resolveClientIp`) */
  clientIpHeader?: string | null;
  /**
   * 요청을 게이트웨이 경로(`/api/v1/...`)로 바꾼다. 받을 경로가 아니면 null — 게이트웨이를 부르지 않고 404 다.
   * 요청 주소를 그대로 넘기지 않고 이 함수가 허락한 경로만 보낸다(열린 중계 금지). 기능 플래그가 꺼졌을 때도 null 을 돌려준다.
   */
  resolvePath: (request: Request) => string | null;
  /** 2xx 에서 받을 `Content-Type`(소문자, 매개변수 없이). 그 밖의 형식이면 중계하지 않고 502 다 */
  allowedContentTypes: readonly string[];
};

const NO_STORE = 'no-store';

/**
 * 브라우저 → Next → 게이트웨이 **익명 GET** 중계(게시 페이지 이미지 `<img src>`, #75). 일반 프록시(`createProxyHandler`)와 다른 점:
 *
 * - **쿠키를 읽지 않는다** — Authorization 을 붙이지 않고, 재발급하지 않으며, Set-Cookie 를 심지 않는다. 로그인한 고객이어도
 *   같은 익명 요청이다. 그래서 일반 프록시의 `private, no-store` 덮어쓰기가 일어나지 않고 서비스의 `public, max-age=300` 이 그대로 남는다
 *   (만료 토큰의 401 · 재발급 일시 장애의 BFF_002 · 재발급 쿠키 때문에 캐시가 꺼지는 일이 없다).
 * - 넘기는 요청 헤더는 `Accept` 하나다. `X-Forwarded-For` 는 일반 프록시와 같은 규칙으로 클라이언트 IP 한 값으로 덮어쓴다.
 * - 본문은 모으지 않고 스트림 그대로 넘긴다(`relay`). 브라우저가 끊으면 게이트웨이 요청도 끊는다(`signal`). Next 데이터 캐시에 넣지 않는다.
 * - GET 만 받는다. HEAD(Next 가 GET 으로 자동 연결한다) 등은 게이트웨이를 부르지 않고 405 다 — 헤더만 보려는 요청에 서비스가 객체를 읽지 않게.
 * - 2xx 인데 `Content-Type` 이 허용 형식이 아니거나 3xx 면 502 `BFF_007`. 4xx · 5xx 는 봉투와 `Retry-After` 를 그대로 중계하되 `no-store` 로 둔다
 *   — 오류를 캐시하면 게시 직후에도 깨진 이미지가 남는다. 연결 실패는 BFF_002 503 이다.
 */
export function createAnonymousGetProxyHandler(
  options: AnonymousGetProxyOptions,
): (request: Request) => Promise<Response> {
  const fetchImpl = options.fetch ?? fetch;
  const allowed = new Set(options.allowedContentTypes.map((type) => type.toLowerCase()));

  return async (request) => {
    if (request.method !== 'GET') {
      return new Response(null, {
        status: 405,
        headers: { allow: 'GET', 'cache-control': NO_STORE },
      });
    }
    const path = options.resolvePath(request);
    if (path === null) {
      return Response.json(errorEnvelope('BFF_001', '존재하지 않는 경로입니다.'), {
        status: 404,
        headers: { 'cache-control': NO_STORE },
      });
    }

    const headers = new Headers();
    const accept = request.headers.get('accept');
    if (accept !== null) headers.set('accept', accept);
    setClientIp(headers, resolveClientIp(request, options.clientIpHeader));

    let upstream: Response;
    try {
      upstream = await fetchImpl(joinUrl(options.gatewayUrl, path), {
        method: 'GET',
        headers,
        redirect: 'manual',
        cache: 'no-store',
        signal: request.signal,
      });
    } catch {
      return Response.json(
        errorEnvelope('BFF_002', '서비스에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.'),
        { status: 503, headers: { 'cache-control': NO_STORE } },
      );
    }

    if (upstream.ok && allowed.has(mediaType(upstream.headers.get('content-type')))) {
      return relay(upstream, []);
    }
    if (upstream.status < 400) {
      await upstream.body?.cancel();
      return Response.json(
        errorEnvelope('BFF_007', '서비스 응답을 해석하지 못했습니다. 잠시 후 다시 시도해 주세요.'),
        { status: 502, headers: { 'cache-control': NO_STORE } },
      );
    }
    const response = relay(upstream, []);
    response.headers.set('cache-control', NO_STORE);
    // 게이트웨이 · LB 가 HTML 오류 페이지를 줘도 같은 출처에서 내용 추측으로 해석되지 않게 한다
    response.headers.set('x-content-type-options', 'nosniff');
    return response;
  };
}

function mediaType(contentType: string | null): string {
  return (contentType ?? '').split(';', 1)[0]!.trim().toLowerCase();
}
