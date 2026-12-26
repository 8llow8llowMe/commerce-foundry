import { loginHandler, requestLoginResult, type LoginHandlerOptions } from './login';
import { clearCookies } from './proxy';
import { joinUrl } from './url';

export const PASSWORD_RESET_PATH = '/api/v1/auth/password-reset';

/**
 * 브라우저 → Next `POST /api/v1/auth/password-reset` → 게이트웨이 고객 비밀번호 재설정(BE #1879, #1880).
 * 공개 API 라 이 브라우저의 기존 세션을 붙이지도 재발급하지도 않는다 — 오래된 access 쿠키 때문에 401 로 막히지 않게.
 * 성공이면 이 브라우저의 인증 쿠키를 지운다. 서버가 폐기하는 것은 재설정한 고객의 refresh 다 — 다른 계정으로 로그인한 브라우저도
 * 쿠키는 지워지지만 그 계정의 refresh 는 서버에 만료까지 남는다. 실패 · 결과를 모르는 응답은 쿠키를 건드리지 않는다.
 * 성공 dataBody 는 `{ socialAccountsUnlinked }`(정확히 true 일 때만 true, BE #1894)만 새로 만든다 — 모르는 칸은 브라우저로 넘기지 않는다.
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
      (dataBody) => ({
        cookies: clearCookies(options.cookies),
        dataBody: {
          socialAccountsUnlinked:
            (dataBody as { socialAccountsUnlinked?: unknown } | null | undefined)
              ?.socialAccountsUnlinked === true,
        },
      }),
    ),
  );
}
