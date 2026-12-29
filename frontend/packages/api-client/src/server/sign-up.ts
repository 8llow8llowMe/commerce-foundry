import { errorEnvelope, isApiEnvelope } from '../envelope';
import { parseRetryAfter } from '../retry-after';
import { isSameOrigin } from './proxy';
import {
  attemptLogin,
  crossSite,
  forwardedHeaders,
  noStore,
  relayFailure,
  unavailable,
  type LoginHandlerOptions,
} from './login';
import { joinUrl } from './url';

export const SIGN_UP_PATH = '/api/v1/auth/sign-up';
const VERIFICATION_REQUEST_PATH = `${SIGN_UP_PATH}/email-verification-requests`;
const VERIFICATION_PATH = `${SIGN_UP_PATH}/email-verifications`;

type SignUpHandlerOptions = LoginHandlerOptions & {
  signUpEmailVerificationEnabled: () => boolean;
};

/** 가입 증표 발급은 공개 요청이며 기존 세션 쿠키를 전달하거나 변경하지 않는다. */
export function createSignUpEmailVerificationHandler(
  options: SignUpHandlerOptions,
  operation: 'request' | 'verify',
): (request: Request) => Promise<Response> {
  const fetchImpl = options.fetch ?? fetch;
  const requesting = operation === 'request';
  const path = requesting ? VERIFICATION_REQUEST_PATH : VERIFICATION_PATH;
  const expectedStatus = requesting ? 202 : 200;

  return async (request) => {
    if (!isSameOrigin(request, new URL(request.url))) return crossSite();
    if (!options.signUpEmailVerificationEnabled()) {
      return noStore(
        Response.json(errorEnvelope('AUTH_081', '이메일 인증을 사용할 수 없습니다.'), {
          status: 503,
        }),
      );
    }
    let upstream: Response;
    let payload: unknown;
    try {
      upstream = await fetchImpl(joinUrl(options.gatewayUrl, path), {
        method: 'POST',
        headers: forwardedHeaders(request, options.clientIpHeader),
        body: await request.text(),
        redirect: 'manual',
        cache: 'no-store',
      });
      payload = await upstream.json();
    } catch {
      return unavailable();
    }
    if (!isApiEnvelope(payload)) return unavailable();
    if (!upstream.ok) return relayFailure(upstream, payload);
    if (upstream.status !== expectedStatus || !payload.dataHeader.success) return unavailable();

    const proof = requesting ? null : readVerificationProof(payload.dataBody);
    if (!requesting && !proof) return unavailable();
    return noStore(
      Response.json(
        { dataHeader: payload.dataHeader, dataBody: proof },
        { status: expectedStatus },
      ),
    );
  };
}

function readVerificationProof(body: unknown) {
  if (typeof body !== 'object' || body === null) return null;
  const { emailVerificationToken, expiresIn } = body as Record<string, unknown>;
  if (typeof emailVerificationToken !== 'string' || !emailVerificationToken.trim()) return null;
  if (typeof expiresIn !== 'number' || !Number.isSafeInteger(expiresIn) || expiresIn <= 0)
    return null;
  return { emailVerificationToken, expiresIn };
}

/**
 * BFF 가입 응답 dataBody. 회원 아이디는 화면에 쓰지 않아 넘기지 않는다.
 * 자동 로그인이 요청 제한(429)에 걸렸으면 `loginRateLimit` 에 그 코드(AUTH_040 · GATEWAY_006 등)와 `Retry-After`(초, 없으면 null)를
 * 알려 로그인 화면이 같은 안내 · 쿨다운을 보이게 한다. 그 밖에는 null 이다.
 */
export type SignUpResult = {
  signedIn: boolean;
  loginRateLimit: { code: string | null; retryAfterSec: number | null } | null;
};

/**
 * 브라우저 → Next `POST /api/v1/auth/sign-up` → 게이트웨이 가입(201 `{memberId}`, 토큰 없음) → 같은 이메일 · 비밀번호로 로그인.
 * 가입 실패(검증 fieldErrors · 409 AUTH_002 · 429 AUTH_041 등)는 봉투와 상태를(429 면 Retry-After 까지) 그대로 중계한다.
 * 가입이 성공하면 로그인 결과와 무관하게 201 이다 — 자동 로그인에 실패해도 계정은 이미 만들어졌으므로 가입 실패로 보이지 않게
 * `signedIn: false` 로 알리고, 화면이 로그인 화면으로 보낸다. 비밀번호는 이 요청 안에서만 쓰고 어디에도 남기지 않는다.
 */
export function createSignUpHandler(
  options: SignUpHandlerOptions,
): (request: Request) => Promise<Response> {
  const login = {
    gatewayUrl: options.gatewayUrl,
    cookies: options.cookies,
    fetch: options.fetch ?? fetch,
  };

  return async (request) => {
    // 가입 직후 로그인 쿠키를 심는다 — 로그인 핸들러와 같은 이유(login CSRF)로 같은 origin 만
    if (!isSameOrigin(request, new URL(request.url))) return crossSite();

    const raw = await request.text();
    const body = readSignUpBody(raw);
    if (
      options.signUpEmailVerificationEnabled() &&
      (typeof body?.emailVerificationToken !== 'string' || !body.emailVerificationToken.trim())
    ) {
      return noStore(
        Response.json(errorEnvelope('AUTH_080', '이메일을 다시 인증해 주세요.'), { status: 400 }),
      );
    }
    const headers = forwardedHeaders(request, options.clientIpHeader);

    let upstream: Response;
    let payload: unknown;
    try {
      upstream = await login.fetch(joinUrl(options.gatewayUrl, SIGN_UP_PATH), {
        method: 'POST',
        headers,
        body: raw,
        redirect: 'manual',
        cache: 'no-store',
      });
      payload = await upstream.json();
    } catch {
      return unavailable();
    }
    if (!isApiEnvelope(payload)) return unavailable();
    if (!upstream.ok || !payload.dataHeader.success) return relayFailure(upstream, payload);

    const email = body?.email;
    const password = body?.password;
    const attempt =
      typeof email === 'string' && typeof password === 'string'
        ? await attemptLogin(login, headers, JSON.stringify({ email, password }))
        : null;
    const result: SignUpResult = {
      signedIn: attempt?.ok === true,
      loginRateLimit:
        attempt?.ok === false && attempt.response.status === 429
          ? {
              code: attempt.resultCode,
              retryAfterSec: parseRetryAfter(attempt.response.headers.get('retry-after')),
            }
          : null,
    };
    const response = noStore(
      Response.json({ dataHeader: payload.dataHeader, dataBody: result }, { status: 201 }),
    );
    if (attempt?.ok) {
      for (const cookie of attempt.cookies) response.headers.append('set-cookie', cookie);
    }
    return response;
  };
}

/** 업스트림 호출 전 증표의 존재만 확인한다. 이메일 일치·만료·사용 여부는 BE가 판정한다. */
function readSignUpBody(raw: string): Record<string, unknown> | null {
  try {
    const value: unknown = JSON.parse(raw);
    return typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}
