import { describe, expect, it, vi } from 'vitest';
import type { AuthCookieConfig } from './cookies';
import { LOGIN_PATH } from './login';
import { SIGN_UP_PATH, createSignUpEmailVerificationHandler, createSignUpHandler } from './sign-up';

const GATEWAY = 'http://gateway.test:8000';
const COOKIES: AuthCookieConfig = {
  accessName: 'cf_at',
  refreshName: 'cf_rt',
  accessMaxAgeSec: 1800,
  refreshMaxAgeSec: 1209600,
  secure: false,
};

const envelope = (status: number, success: boolean, body: unknown, code: string | null = null) =>
  new Response(
    JSON.stringify({
      dataHeader: { success, resultCode: code, resultMessage: null, fieldErrors: null },
      dataBody: body,
    }),
    { status, headers: { 'content-type': 'application/json' } },
  );

const TOKENS = {
  accessToken: 'access-1',
  accessTokenExpiresIn: 900,
  refreshToken: 'refresh-1',
  refreshTokenExpiresIn: 3600,
};

const SIGN_UP_BODY = {
  email: 'a@test.com',
  password: 'abcd1234',
  emailVerificationToken: 'signup-proof-fixture',
  name: '홍길동',
  phone: null,
  agreements: { termsOfService: true, privacyPolicy: true, marketing: false },
};

const { emailVerificationToken: _proof, ...LEGACY_SIGN_UP_BODY } = SIGN_UP_BODY;

const signUp = (
  headers: Record<string, string> = { 'sec-fetch-site': 'same-origin' },
  body: object = SIGN_UP_BODY,
) =>
  new Request(`http://localhost:3000${SIGN_UP_PATH}`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', 'accept-language': 'en', ...headers },
    body: JSON.stringify(body),
  });

const optionsWith = (fetchImpl: typeof fetch, enabled = true) => ({
  gatewayUrl: GATEWAY,
  cookies: COOKIES,
  fetch: fetchImpl,
  signUpEmailVerificationEnabled: () => enabled,
});

const handlerWith = (fetchImpl: typeof fetch, enabled = true) =>
  createSignUpHandler(optionsWith(fetchImpl, enabled));

const bodyOf = (init: RequestInit | undefined) =>
  typeof init?.body === 'string' ? init.body : new TextDecoder().decode(init?.body as ArrayBuffer);

describe('createSignUpHandler', () => {
  it('가입이 되면 같은 이메일 · 비밀번호로 로그인해 쿠키를 심고 201 signedIn true 를 돌려준다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, true, { memberId: '7' }))
      .mockResolvedValueOnce(envelope(200, true, TOKENS));
    const res = await handlerWith(fetchImpl)(signUp());

    expect(res.status).toBe(201);
    expect(res.headers.get('cache-control')).toBe('no-store');
    const body = await res.json();
    expect(body.dataBody).toEqual({
      signedIn: true,
      loginRateLimit: null,
    });
    expect(JSON.stringify(body)).not.toContain('access-1');
    expect(res.headers.getSetCookie()).toEqual([
      'cf_at=access-1; Path=/; HttpOnly; SameSite=Lax; Max-Age=900',
      'cf_rt=refresh-1; Path=/; HttpOnly; SameSite=Lax; Max-Age=3600',
    ]);

    const [signUpUrl, signUpInit] = fetchImpl.mock.calls[0]!;
    expect(signUpUrl).toBe(`${GATEWAY}${SIGN_UP_PATH}`);
    expect(JSON.parse(bodyOf(signUpInit))).toEqual(SIGN_UP_BODY);

    const [loginUrl, loginInit] = fetchImpl.mock.calls[1]!;
    expect(loginUrl).toBe(`${GATEWAY}${LOGIN_PATH}`);
    // 로그인에는 두 칸만 — 이름 · 연락처 · 동의는 넘기지 않는다
    expect(JSON.parse(bodyOf(loginInit))).toEqual({ email: 'a@test.com', password: 'abcd1234' });
  });

  it('게이트웨이에는 쿠키 · 인증 헤더를 넘기지 않는다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, true, { memberId: '7' }))
      .mockResolvedValueOnce(envelope(200, true, TOKENS));
    await handlerWith(fetchImpl)(signUp({ 'sec-fetch-site': 'same-origin', cookie: 'cf_at=old' }));

    for (const [, init] of fetchImpl.mock.calls) {
      const headers = new Headers(init?.headers);
      expect(headers.get('accept-language')).toBe('en');
      expect(headers.get('cookie')).toBeNull();
      expect(headers.get('authorization')).toBeNull();
    }
  });

  it('가입 실패(409 AUTH_002 · 검증)는 상태 · 봉투를 그대로 중계하고 로그인하지 않는다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValue(envelope(409, false, null, 'AUTH_002'));
    const res = await handlerWith(fetchImpl)(signUp());

    expect(res.status).toBe(409);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'AUTH_002' } });
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(res.headers.getSetCookie()).toEqual([]);
  });

  it('가입은 됐는데 자동 로그인이 실패하면 201 signedIn false — 가입 실패로 보이지 않게', async () => {
    for (const loginResult of [
      () => Promise.resolve(envelope(400, false, null, 'AUTH_001')),
      () => Promise.reject(new Error('down')),
      () => Promise.resolve(envelope(200, true, { accessToken: 'a' })),
    ]) {
      const fetchImpl = vi
        .fn<typeof fetch>()
        .mockResolvedValueOnce(envelope(201, true, { memberId: '7' }))
        .mockImplementationOnce(loginResult);
      const res = await handlerWith(fetchImpl)(signUp());

      expect(res.status).toBe(201);
      expect((await res.json()).dataBody).toEqual({
        signedIn: false,
        loginRateLimit: null,
      });
      expect(res.headers.getSetCookie()).toEqual([]);
    }
  });

  it('가입 시도 제한(429 AUTH_041)은 Retry-After 와 함께 중계하고 로그인하지 않는다', async () => {
    const limited = envelope(429, false, null, 'AUTH_041');
    limited.headers.set('retry-after', '120');
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(limited);
    const res = await handlerWith(fetchImpl)(signUp());

    expect(res.status).toBe(429);
    expect(res.headers.get('retry-after')).toBe('120');
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('자동 로그인이 시도 제한(429)이면 signedIn false 와 함께 그 Retry-After 를 알린다', async () => {
    const limited = envelope(429, false, null, 'AUTH_040');
    limited.headers.set('retry-after', '840');
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, true, { memberId: '7' }))
      .mockResolvedValueOnce(limited);
    const res = await handlerWith(fetchImpl)(signUp());

    expect(res.status).toBe(201);
    expect((await res.json()).dataBody).toEqual({
      signedIn: false,
      loginRateLimit: { code: 'AUTH_040', retryAfterSec: 840 },
    });
    expect(res.headers.getSetCookie()).toEqual([]);
  });

  it('다른 사이트에서 온 요청은 게이트웨이로 보내지 않는다', async () => {
    const fetchImpl = vi.fn<typeof fetch>();
    const res = await handlerWith(fetchImpl)(signUp({ 'sec-fetch-site': 'cross-site' }));

    expect(res.status).toBe(403);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('가입 연결 실패 · 봉투 아님은 BFF_002 503 이다', async () => {
    for (const fetchImpl of [
      vi.fn<typeof fetch>().mockRejectedValue(new Error('down')),
      vi.fn<typeof fetch>().mockResolvedValue(new Response('<html>', { status: 502 })),
    ]) {
      const res = await handlerWith(fetchImpl)(signUp());
      expect(res.status).toBe(503);
      expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_002' } });
    }
  });

  it('가입과 이어지는 로그인 모두 X-Forwarded-For 를 클라이언트 IP 한 값으로 보낸다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async (input) =>
      String(input).endsWith(SIGN_UP_PATH)
        ? envelope(201, true, { memberId: '1' })
        : envelope(200, true, TOKENS),
    );
    await handlerWith(fetchImpl)(
      signUp({
        'sec-fetch-site': 'same-origin',
        'x-forwarded-for': '1.2.3.4',
        'x-real-ip': '203.0.113.7',
      }),
    );

    expect(fetchImpl).toHaveBeenCalledTimes(2);
    for (const [, init] of fetchImpl.mock.calls) {
      expect(new Headers(init?.headers).get('x-forwarded-for')).toBe('203.0.113.7');
    }
  });
});

describe('sign-up verification contract', () => {
  it('allows legacy signup and automatic login without a proof when disabled', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(envelope(201, true, { memberId: '7' }))
      .mockResolvedValueOnce(envelope(200, true, TOKENS));
    const res = await handlerWith(fetchImpl, false)(signUp(undefined, LEGACY_SIGN_UP_BODY));

    expect(res.status).toBe(201);
    expect((await res.json()).dataBody.signedIn).toBe(true);
    expect(res.headers.getSetCookie()).toHaveLength(2);
    expect(fetchImpl).toHaveBeenCalledTimes(2);
    expect(JSON.parse(bodyOf(fetchImpl.mock.calls[0]?.[1]))).toEqual(LEGACY_SIGN_UP_BODY);
  });

  it.each(['request', 'verify'] as const)(
    'gates %s before the gateway when disabled',
    async (op) => {
      const fetchImpl = vi.fn<typeof fetch>();
      const handler = createSignUpEmailVerificationHandler(optionsWith(fetchImpl, false), op);
      expect((await handler(signUp({ 'sec-fetch-site': 'cross-site' }))).status).toBe(403);
      const res = await handler(signUp());

      expect(res.status).toBe(503);
      expect(res.headers.get('cache-control')).toBe('no-store');
      expect((await res.json()).dataHeader.resultCode).toBe('AUTH_081');
      expect(fetchImpl).not.toHaveBeenCalled();
    },
  );

  it.each([
    [400, 'AUTH_080', false],
    [503, 'AUTH_081', true],
    [503, 'AUTH_013', true],
  ] as const)('relays %s %s without retry or login', async (status, code, enabled) => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(status, false, null, code));
    const res = await handlerWith(
      fetchImpl,
      enabled,
    )(signUp(undefined, enabled ? SIGN_UP_BODY : LEGACY_SIGN_UP_BODY));

    expect(res.status).toBe(status);
    expect((await res.json()).dataHeader.resultCode).toBe(code);
    expect(res.headers.getSetCookie()).toEqual([]);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('rejects missing proof before calling the gateway and relays a rejected proof without login', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValue(envelope(400, false, null, 'AUTH_080'));
    const handler = handlerWith(fetchImpl);
    const missing = await handler(
      signUp(undefined, { ...SIGN_UP_BODY, emailVerificationToken: '' }),
    );
    expect(missing.status).toBe(400);
    expect((await missing.json()).dataHeader.resultCode).toBe('AUTH_080');
    expect(fetchImpl).not.toHaveBeenCalled();

    const rejected = await handler(
      signUp(undefined, { ...SIGN_UP_BODY, email: 'different@example.test' }),
    );
    expect(rejected.status).toBe(400);
    expect((await rejected.json()).dataHeader.resultCode).toBe('AUTH_080');
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(rejected.headers.getSetCookie()).toEqual([]);
  });

  it.each([
    ['request', 'email-verification-requests', 202, { email: 'a@example.test' }, null],
    [
      'verify',
      'email-verifications',
      200,
      { email: 'a@example.test', code: '123456' },
      { emailVerificationToken: 'signup-proof-fixture', expiresIn: 300 },
    ],
  ] as const)(
    'forwards %s with no session and returns the no-store contract',
    async (op, suffix, status, body, result) => {
      const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(status, true, result));
      const handler = createSignUpEmailVerificationHandler(optionsWith(fetchImpl), op);
      const req = new Request(`https://shop.example.test${SIGN_UP_PATH}/${suffix}`, {
        method: 'POST',
        headers: {
          'sec-fetch-site': 'same-origin',
          'content-type': 'application/json',
          'accept-language': 'en',
          cookie: 'cf_at=old',
        },
        body: JSON.stringify(body),
      });
      const res = await handler(req);
      expect(res.status).toBe(status);
      expect(res.headers.get('cache-control')).toBe('no-store');
      expect(res.headers.getSetCookie()).toEqual([]);
      expect((await res.json()).dataBody).toEqual(result);
      expect(fetchImpl.mock.calls[0]?.[0]).toBe(`${GATEWAY}${SIGN_UP_PATH}/${suffix}`);
      expect(JSON.parse(bodyOf(fetchImpl.mock.calls[0]?.[1]))).toEqual(body);
      const headers = new Headers(fetchImpl.mock.calls[0]?.[1]?.headers);
      expect(headers.get('cookie')).toBeNull();
      expect(headers.get('accept-language')).toBe('en');
    },
  );

  it('rejects cross-site requests, preserves Retry-After and fails closed on an invalid proof response', async () => {
    const limited = envelope(429, false, null, 'AUTH_041');
    limited.headers.set('Retry-After', '90');
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(limited)
      .mockResolvedValueOnce(
        envelope(200, true, { emailVerificationToken: 'proof', expiresIn: 0 }),
      );
    const handler = createSignUpEmailVerificationHandler(optionsWith(fetchImpl), 'verify');
    const request = (origin: string) =>
      new Request(`https://shop.example.test${SIGN_UP_PATH}/email-verifications`, {
        method: 'POST',
        headers: { origin },
        body: '{}',
      });
    expect((await handler(request('https://other.example.test'))).status).toBe(403);
    expect(fetchImpl).not.toHaveBeenCalled();
    const rateLimited = await handler(request('https://shop.example.test'));
    expect(rateLimited.status).toBe(429);
    expect(rateLimited.headers.get('Retry-After')).toBe('90');
    expect((await rateLimited.json()).dataHeader.resultCode).toBe('AUTH_041');
    expect((await handler(request('https://shop.example.test'))).status).toBe(503);
  });
});
