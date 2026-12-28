import { errorEnvelope, isApiEnvelope } from '../envelope';
import { WITHDRAWAL_MEMBER_HEADER } from '../withdrawal-member';
import { memberIdOfAccessToken } from './access-token';
import { readCookie, readRefreshCookie } from './cookies';
import {
  crossSite,
  forwardedHeaders,
  relayFailure,
  unavailable,
  type LoginHandlerOptions,
} from './login';
import { clearCookies, isSameOrigin, issueCookies } from './proxy';
import { reissueTokens, type TokenPair } from './reissue';
import { joinUrl } from './url';

export const WITHDRAWAL_PATH = '/api/v1/members/me/withdrawal';

/**
 * 브라우저 → Next `POST /api/v1/members/me/withdrawal` → 게이트웨이 회원 탈퇴 실행(BE #884, #1935). 되돌릴 수 없다.
 * refresh 토큰은 httpOnly 쿠키라 여기서 꺼내 본문에 넣는다. 브라우저 본문에서는 `currentPassword` 문자열만 읽는다.
 * 일반 프록시를 쓰지 않는 이유: 401 뒤 재발급하면 refresh 가 회전하는데 본문에는 옛 refresh 가 남는다.
 *
 * - 화면이 탈퇴할 계정으로 보인 회원(`WITHDRAWAL_MEMBER_HEADER`)과 **실제로 보낼 access 토큰**의 회원이 같을 때만 보낸다. 재발급한 뒤에도
 *   다시 본다. 다르거나 헤더 · 토큰을 읽을 수 없으면 게이트웨이를 부르지 않고 409 `BFF_008` 이다 — 다른 탭에서 계정이 바뀌면
 *   지금 쿠키의 계정이 탈퇴되고, 간편 로그인 전용 계정은 비밀번호로도 걸러지지 않는다.
 * - access 가 없으면 먼저 재발급하고, 첫 401 이면 재발급한 뒤 새 토큰 쌍으로 **한 번만** 다시 보낸다. 그 밖의 응답 · 연결 끊김에는
 *   다시 보내지 않는다 — 이미 처리됐을 수 있다.
 * - 200 + 성공 봉투 + `withdrawnAt` 문자열이면 인증 쿠키를 지운다. 모양이 다른 2xx 는 성공으로 넘기지 않고 BFF_002 503 이다.
 * - 성공이 아니면 재발급으로 받은 새 쿠키를 심는다(연결 끊김 포함). 재발급이 거절됐으면 쿠키를 지우고 401 을 넘긴다.
 * - 응답은 언제나 `private, no-store` 이고 토큰 · 비밀번호 · 상류의 Set-Cookie 를 싣지 않는다.
 */
export function createWithdrawalHandler(
  options: LoginHandlerOptions,
): (request: Request) => Promise<Response> {
  const withdraw = withdrawalAttempt(options);
  return async (request) => {
    const response = isSameOrigin(request, new URL(request.url))
      ? await withdraw(request)
      : crossSite();
    response.headers.set('cache-control', 'private, no-store');
    return response;
  };
}

function withdrawalAttempt(options: LoginHandlerOptions) {
  const fetchImpl = options.fetch ?? fetch;
  const { gatewayUrl, cookies } = options;

  return async (request: Request): Promise<Response> => {
    const input = await readInput(request);
    const cookieHeader = request.headers.get('cookie');
    const accessToken = readCookie(cookieHeader, cookies.accessName);
    const refreshToken = readRefreshCookie(cookieHeader, cookies);
    const headers = forwardedHeaders(request, options.clientIpHeader);
    headers.set('content-type', 'application/json');
    const clientIp = headers.get('x-forwarded-for');
    const expectedMember = request.headers.get(WITHDRAWAL_MEMBER_HEADER);
    const isExpectedMember = (access: string) =>
      expectedMember !== null && memberIdOfAccessToken(access) === expectedMember;
    // 비교할 회원을 모르면 재발급도 하지 않는다. 토큰이 아예 없으면 아래에서 게이트웨이의 401 을 넘긴다
    if (accessToken ? !isExpectedMember(accessToken) : refreshToken && !expectedMember) {
      return memberChanged();
    }

    const send = (access: string | null, refresh: string | null) => {
      const sent = new Headers(headers);
      if (access) sent.set('authorization', `Bearer ${access}`);
      return fetchImpl(joinUrl(gatewayUrl, WITHDRAWAL_PATH), {
        method: 'POST',
        headers: sent,
        // 토큰 없는 요청은 401 봉투를 받으려고 보낼 뿐이라 비밀번호를 싣지 않는다.
        // 읽을 수 없는 본문에는 refresh 도 넣지 않는다 — 본인 확인을 통과할 수 없어 게이트웨이가 거절한다
        body: JSON.stringify(
          access && input ? { ...input, ...(refresh ? { refreshToken: refresh } : {}) } : {},
        ),
        redirect: 'manual',
        cache: 'no-store',
      });
    };
    const reissue = async (refresh: string): Promise<TokenPair | null> => {
      const result = await reissueTokens(gatewayUrl, refresh, fetchImpl, clientIp);
      if (result.status === 'unavailable') throw new Error('reissue unavailable');
      return result.status === 'issued' ? result.pair : null;
    };

    let issued: TokenPair | null = null;
    try {
      let upstream: Response;
      if (accessToken || !refreshToken) {
        upstream = await send(accessToken, refreshToken);
        if (upstream.status === 401 && refreshToken) {
          issued = await reissue(refreshToken);
          if (!issued) return withCookies(await settle(upstream), clearCookies(cookies));
          await upstream.body?.cancel();
          if (!isExpectedMember(issued.accessToken)) {
            return withCookies(memberChanged(), issueCookies(cookies, issued));
          }
          upstream = await send(issued.accessToken, issued.refreshToken);
        }
      } else {
        issued = await reissue(refreshToken);
        // 끝난 세션이다 — 토큰 없이 보내 게이트웨이의 401 을 넘긴다
        if (!issued)
          return withCookies(await settle(await send(null, null)), clearCookies(cookies));
        if (!isExpectedMember(issued.accessToken)) {
          return withCookies(memberChanged(), issueCookies(cookies, issued));
        }
        // 방금 받은 토큰이 401 이면 다시 재발급해도 같다
        upstream = await send(issued.accessToken, issued.refreshToken);
      }

      const response = await settle(upstream);
      if (response.ok) return withCookies(response, clearCookies(cookies));
      return withCookies(response, issued ? issueCookies(cookies, issued) : []);
    } catch {
      return withCookies(unavailable(), issued ? issueCookies(cookies, issued) : []);
    }
  };
}

/** 게이트웨이 응답을 브라우저에 줄 새 응답으로. 상류의 헤더(Set-Cookie 등)와 모르는 칸은 넘기지 않는다 */
async function settle(upstream: Response): Promise<Response> {
  const payload: unknown = await upstream.json().catch(() => null);
  if (!isApiEnvelope(payload)) return unavailable();
  const { dataHeader } = payload;
  if (upstream.status >= 400) return relayFailure(upstream, { dataHeader, dataBody: null });

  const withdrawnAt = (payload.dataBody as { withdrawnAt?: unknown } | null | undefined)
    ?.withdrawnAt;
  if (upstream.status !== 200 || !dataHeader.success || typeof withdrawnAt !== 'string') {
    return unavailable();
  }
  return Response.json({ dataHeader, dataBody: { withdrawnAt } }, { status: 200 });
}

function memberChanged(): Response {
  return Response.json(
    errorEnvelope('BFF_008', '로그인한 계정이 바뀌었습니다. 화면을 새로 고쳐 확인해 주세요.'),
    { status: 409 },
  );
}

function withCookies(response: Response, setCookies: string[]): Response {
  for (const cookie of setCookies) response.headers.append('set-cookie', cookie);
  return response;
}

/** 브라우저 본문에서 `currentPassword` 문자열만. JSON 객체가 아니면 null(읽을 수 없는 본문) */
async function readInput(request: Request): Promise<{ currentPassword?: string } | null> {
  try {
    const value: unknown = await request.json();
    if (typeof value !== 'object' || value === null || Array.isArray(value)) return null;
    const { currentPassword } = value as Record<string, unknown>;
    return typeof currentPassword === 'string' ? { currentPassword } : {};
  } catch {
    return null;
  }
}
