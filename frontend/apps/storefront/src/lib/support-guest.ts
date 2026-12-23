import { isApiEnvelope } from '@cf/api-client';
import {
  clearGuestSessionCookie,
  GUEST_SESSION_COOKIE,
  hasAuthCookie,
  readCookie,
  readGuestSessionToken,
} from '@cf/api-client/server';
import { authCookies } from './auth-cookies';
import { supportGuestEnabled } from './env';

// 서버 전용. 비회원 상담 자격(httpOnly 쿠키 cf_gs)을 게이트웨이 헤더로 바꾸고, 쓸 수 없게 된 쿠키를 지운다(#223).

/** 자격이 없거나 형식이 틀렸거나 만료 · 폐기됐다는 BE 코드. 다시 쓸 수 없으므로 쿠키를 지운다 */
const GUEST_SESSION_INVALID = 'GUEST_SESSION_001';

/** 비회원 상담 요청에 실을 헤더. 플래그가 꺼졌거나 쿠키가 없거나 형식이 틀리면 undefined 다 */
export function supportGuestHeaders(request: Request): Record<string, string> | undefined {
  if (!supportGuestEnabled()) return undefined;
  const token = readGuestSessionToken(request.headers.get('cookie'));
  return token === null ? undefined : { 'x-support-guest-token': token };
}

/**
 * 상담 프록시 응답에 `cf_gs` 삭제를 더한다. 지우는 경우는 둘뿐이고 그 밖의 응답은 손대지 않는다.
 * - 인증 쿠키와 함께 왔다 — 로그인한 브라우저에 남은 비회원 자격이다(플래그와 무관).
 * - 보낸 자격이 401 `GUEST_SESSION_001` 로 거절됐다. 다른 401 · 409(동시 요청) · 429 · 503 은 자격이 살아 있을 수 있어 그대로 둔다.
 */
export async function settleSupportGuestCookie(
  request: Request,
  response: Response,
): Promise<Response> {
  const cookieHeader = request.headers.get('cookie');
  const obsolete = hasAuthCookie(cookieHeader, authCookies)
    ? readCookie(cookieHeader, GUEST_SESSION_COOKIE) !== null
    : response.status === 401 &&
      supportGuestHeaders(request) !== undefined &&
      (await resultCodeOf(response)) === GUEST_SESSION_INVALID;
  if (obsolete) {
    clearSupportGuestCookie(response);
    // 쿠키를 바꾸는 응답은 공유 캐시에 남기지 않는다(프록시 relay 와 같은 규칙)
    response.headers.set('cache-control', 'private, no-store');
  }
  return response;
}

/**
 * 로그인 · 가입 · 소셜 로그인 · 로그아웃 핸들러를 감싸 **성공 응답에만** `cf_gs` 삭제를 더한다.
 * 쿠키 Path 가 `/api/v1/support` 라 이 경로에는 `cf_gs` 가 오지 않는다 — 있는지 볼 수 없으므로 조건 없이 지운다.
 * 플래그가 꺼져 있어도 지운다 — 껐다 켠 뒤 예전 비회원 대화가 되살아나지 않게.
 */
export function clearsSupportGuest<Args extends unknown[]>(
  handler: (...args: Args) => Promise<Response>,
): (...args: Args) => Promise<Response> {
  return async (...args) => {
    const response = await handler(...args);
    if (response.ok) clearSupportGuestCookie(response);
    return response;
  };
}

function clearSupportGuestCookie(response: Response): void {
  response.headers.append('set-cookie', clearGuestSessionCookie(authCookies.secure));
}

/** 본문은 브라우저로 그대로 나가야 하므로 사본에서 읽는다. 봉투가 아니면 null */
async function resultCodeOf(response: Response): Promise<string | null> {
  try {
    const payload: unknown = await response.clone().json();
    return isApiEnvelope(payload) ? payload.dataHeader.resultCode : null;
  } catch {
    return null;
  }
}
