import { errorEnvelope, isApiEnvelope, type ApiEnvelope } from '../envelope';
import { resolveClientIp, setClientIp } from './client-ip';
import { hasAuthCookie, readCookie, serializeCookie, type AuthCookieConfig } from './cookies';
import { crossSite, relayFailure, unavailable } from './login';
import { isSameOrigin } from './proxy';
import { joinUrl } from './url';

export type GuestSessionHandlerOptions = {
  gatewayUrl: string;
  /** 회원 여부 판정과 `Secure` 조건. 비회원 쿠키도 인증 쿠키와 같은 조건으로 `Secure` 를 붙인다 */
  cookies: AuthCookieConfig;
  /** 요청마다 읽는 플래그. 꺼져 있으면 게이트웨이를 부르지 않고 404 다 */
  enabled: () => boolean;
  fetch?: typeof fetch;
  /** 클라이언트 IP 를 읽을 헤더(`ProxyOptions.clientIpHeader` 와 같다) */
  clientIpHeader?: string | null;
};

export const GUEST_SESSION_PATH = '/api/v1/support/guest-sessions';
export const GUEST_SESSION_COOKIE = 'cf_gs';
/** 상담 요청에만 실린다. 다른 경로(로그인 · 주문 등)에는 브라우저가 보내지 않는다 */
const COOKIE_PATH = '/api/v1/support';
/** BE 자격 만료(P7D)와 같은 상한 */
const MAX_AGE_SEC = 60 * 60 * 24 * 7;
/** 32바이트 난수의 base64url 무패딩 */
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;

/**
 * 브라우저 → Next `POST /api/v1/support/guest-sessions` → 게이트웨이 비회원 상담 자격 발급(BE #470 B2b-1, #223).
 * BE 는 토큰을 응답 본문으로 주므로 BFF 가 받아 httpOnly 쿠키(`cf_gs`)로 심고, 브라우저에는 토큰을 뺀 성공 봉투(dataBody null)만 준다.
 * **인증 쿠키가 하나라도 있으면 발급하지 않는다**(403) — refresh 만 남은 회원이 비회원 자격을 받지 않게. 형식이 맞는 `cf_gs` 가 이미 있으면
 * 그대로 200 이다(다시 발급하면 진행 중인 대화를 잃는다). 만료 · 폐기 여부는 상담 요청의 401 이 알려 준다.
 * 실패는 상류 봉투를 그대로 넘기지 않고 status · resultCode · resultMessage · Retry-After 만 옮긴다.
 * `DELETE` 는 쿠키만 지운다 — BE 에 공개 폐기 API 가 없어 게이트웨이를 부르지 않는다.
 */
export function createGuestSessionHandler(
  options: GuestSessionHandlerOptions,
): (request: Request) => Promise<Response> {
  const fetchImpl = options.fetch ?? fetch;

  const respond = async (request: Request): Promise<Response> => {
    if (!options.enabled()) {
      return Response.json(errorEnvelope('BFF_001', '존재하지 않는 경로입니다.'), { status: 404 });
    }
    if (!isSameOrigin(request, new URL(request.url))) return crossSite();
    if (request.method === 'DELETE')
      return success(clearGuestSessionCookie(options.cookies.secure));

    const cookieHeader = request.headers.get('cookie');
    // 회원(access 만료 포함)도 같은 403 `BFF_003` 이다
    if (hasAuthCookie(cookieHeader, options.cookies)) return crossSite();
    if (readGuestSessionToken(cookieHeader) !== null) return success();

    let upstream: Response;
    let payload: unknown;
    try {
      upstream = await fetchImpl(joinUrl(options.gatewayUrl, GUEST_SESSION_PATH), {
        method: 'POST',
        headers: setClientIp(
          new Headers({ accept: 'application/json' }),
          resolveClientIp(request, options.clientIpHeader),
        ),
        redirect: 'manual',
        cache: 'no-store',
      });
      payload = await upstream.json();
    } catch {
      return unavailable();
    }
    if (!isApiEnvelope(payload)) return unavailable();
    if (upstream.status >= 400) return relayFailure(upstream, failureOf(payload));

    // 계약(201 + 토큰 + 미래 만료)과 다르면 발급된 척하지 않는다
    const issued =
      upstream.status === 201 && payload.dataHeader.success ? readIssued(payload.dataBody) : null;
    return issued
      ? success(guestSessionCookie(issued.token, issued.maxAgeSec, options.cookies.secure))
      : unavailable();
  };

  return async (request) => {
    const response = await respond(request);
    response.headers.set('cache-control', 'private, no-store');
    return response;
  };
}

/** 쿠키의 비회원 자격. 발급 형식이 아니면 없는 것으로 본다(게이트웨이로 보내지 않는다) */
export function readGuestSessionToken(cookieHeader: string | null): string | null {
  const token = readCookie(cookieHeader, GUEST_SESSION_COOKIE);
  return token !== null && TOKEN_PATTERN.test(token) ? token : null;
}

export function clearGuestSessionCookie(secure: boolean): string {
  return guestSessionCookie('', 0, secure);
}

/** 심기와 지우기가 같은 속성을 쓴다 — Path 가 다르면 브라우저가 다른 쿠키로 보아 지워지지 않는다 */
function guestSessionCookie(value: string, maxAgeSec: number, secure: boolean): string {
  return serializeCookie(GUEST_SESSION_COOKIE, value, maxAgeSec, secure, {
    path: COOKIE_PATH,
    sameSite: 'Strict',
  });
}

/** 발급 dataBody `{ token, expiresAt }`. 형식이 다르거나 남은 시간이 1초 미만이면(쿠키가 곧바로 지워진다) null */
function readIssued(body: unknown): { token: string; maxAgeSec: number } | null {
  if (typeof body !== 'object' || body === null) return null;
  const { token, expiresAt } = body as Record<string, unknown>;
  if (typeof token !== 'string' || !TOKEN_PATTERN.test(token)) return null;
  if (typeof expiresAt !== 'string') return null;
  const remainingSec = Math.floor((Date.parse(expiresAt) - Date.now()) / 1000);
  return remainingSec >= 1 ? { token, maxAgeSec: Math.min(remainingSec, MAX_AGE_SEC) } : null;
}

/** 상류 실패 봉투에서 코드와 문구만 옮긴다 */
function failureOf({ dataHeader }: ApiEnvelope<unknown>): ApiEnvelope<null> {
  const { resultCode, resultMessage } = dataHeader;
  return {
    dataHeader: {
      success: false,
      resultCode: typeof resultCode === 'string' ? resultCode : null,
      resultMessage: typeof resultMessage === 'string' ? resultMessage : null,
      fieldErrors: null,
    },
    dataBody: null,
  };
}

function success(cookie?: string): Response {
  const body: ApiEnvelope<null> = {
    dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
    dataBody: null,
  };
  const response = Response.json(body, { status: 200 });
  if (cookie) response.headers.append('set-cookie', cookie);
  return response;
}
