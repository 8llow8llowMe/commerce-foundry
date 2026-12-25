import { loginHandler, requestLoginResult, type LoginHandlerOptions } from './login';
import { clearCookies } from './proxy';
import { joinUrl } from './url';

export const PASSWORD_RESET_PATH = '/api/v1/auth/password-reset';

/**
 * 브라우저 → Next `POST /api/v1/auth/password-reset` → 게이트웨이 고객 비밀번호 재설정(BE #1879, #1880).
 * 공개 API 라 이 브라우저의 기존 세션을 붙이지도 재발급하지도 않는다 — 오래된 access 쿠키 때문에 401 로 막히지 않게.
 * 성공이면 서버가 그 고객의 refresh 를 모두 폐기했으므로 이 브라우저의 인증 쿠키를 지운다. 실패 · 결과를 모르는 응답은 쿠키를 건드리지 않는다.
 * 실패 봉투 · 상태(429 면 Retry-After 까지)는 그대로 중계하고, 같은 origin 검사 · 클라이언트 IP · no-store 는 로그인 핸들러와 같다.
 */
export function createPasswordResetHandler(
  options: LoginHandlerOptions,
): (request: Request) => Promise<Response> {
  const fetchImpl = options.fetch ?? fetch;
  return loginHandler(options, (headers, body) =>
    requestLoginResult(
      fetchImpl,
      joinUrl(options.gatewayUrl, PASSWORD_RESET_PATH),
      headers,
      body,
      (dataBody) => ({ cookies: clearCookies(options.cookies), dataBody }),
    ),
  );
}
