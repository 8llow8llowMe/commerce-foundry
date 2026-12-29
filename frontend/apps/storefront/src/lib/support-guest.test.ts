import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const upstream = vi.fn<typeof fetch>();
const CLEARED = 'cf_gs=; Path=/api/v1/support; HttpOnly; SameSite=Strict; Max-Age=0';
const SESSION = [
  'cf_at=access-1; Path=/; HttpOnly; SameSite=Lax; Max-Age=1800',
  'cf_rt=refresh-1; Path=/; HttpOnly; SameSite=Lax; Max-Age=1209600',
];
const SIGNED_OUT = [
  'cf_at=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
  'cf_rt=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
];

const envelope = (status: number, dataBody: unknown = null, resultCode: string | null = null) =>
  Response.json(
    {
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    },
    { status },
  );
const tokens = () => envelope(200, { accessToken: 'access-1', refreshToken: 'refresh-1' });

const request = (path: string, site = 'same-origin') =>
  new Request(`http://localhost:3000/api/v1/auth/${path}`, {
    method: 'POST',
    headers: { 'sec-fetch-site': site, 'content-type': 'application/json' },
    body: JSON.stringify({
      email: 'guest@example.test',
      password: 'synthetic',
      ...(path === 'sign-up' ? { emailVerificationToken: 'signup-proof-fixture' } : {}),
    }),
  });

const login = async (site?: string) =>
  (await import('@/app/api/v1/auth/login/route')).POST(request('login', site));
const signUp = async (site?: string) =>
  (await import('@/app/api/v1/auth/sign-up/route')).POST(request('sign-up', site));
const social = async (site?: string, provider = 'kakao') =>
  (await import('@/app/api/v1/auth/oauth/[provider]/login/route')).POST(
    request(`oauth/${provider}/login`, site),
    { params: Promise.resolve({ provider }) },
  );
const logout = async (site?: string) =>
  (await import('@/app/api/v1/auth/logout/route')).POST(request('logout', site));

describe('로그인 · 로그아웃 응답의 비회원 자격 정리', () => {
  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset();
    vi.stubGlobal('fetch', upstream);
    vi.stubEnv('GATEWAY_URL', 'http://gateway.test:8000');
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  // 플래그를 켜지 않은 상태다 — 껐다 켠 뒤 예전 대화가 되살아나지 않도록 플래그와 무관하게 지운다
  it.each([
    ['로그인', login],
    ['소셜 로그인', social],
  ])('%s 성공은 세션 쿠키 둘에 cf_gs 삭제를 더한다', async (_, run) => {
    upstream.mockResolvedValue(tokens());
    const response = await run();
    expect(response.status).toBe(200);
    expect(response.headers.getSetCookie()).toEqual([...SESSION, CLEARED]);
    expect(await response.json()).toMatchObject({ dataBody: null });
  });

  it('가입 성공은 자동 로그인 결과와 무관하게 cf_gs 를 지운다', async () => {
    upstream
      .mockResolvedValueOnce(envelope(201, { memberId: '1' }))
      .mockResolvedValueOnce(tokens());
    const signedIn = await signUp();
    expect(signedIn.status).toBe(201);
    expect(signedIn.headers.getSetCookie()).toEqual([...SESSION, CLEARED]);

    upstream
      .mockResolvedValueOnce(envelope(201, { memberId: '1' }))
      .mockResolvedValueOnce(envelope(429, null, 'AUTH_040'));
    const accountOnly = await signUp();
    expect(accountOnly.status).toBe(201);
    expect(accountOnly.headers.getSetCookie()).toEqual([CLEARED]);
  });

  it('로그아웃은 서버 정리가 실패해도 cf_gs 까지 지운다', async () => {
    upstream.mockRejectedValue(new TypeError('fetch failed'));
    const response = await logout();
    expect(response.status).toBe(200);
    expect(response.headers.getSetCookie()).toEqual([...SIGNED_OUT, CLEARED]);
  });

  it.each([
    ['로그인', login],
    ['가입', signUp],
    ['소셜 로그인', social],
  ])('%s 실패 · 연결 실패 · 계약 불일치에는 붙이지 않는다', async (_, run) => {
    for (const fail of [
      () => upstream.mockResolvedValueOnce(envelope(400, null, 'AUTH_001')),
      () => upstream.mockResolvedValueOnce(envelope(429, null, 'AUTH_040')),
      () => upstream.mockRejectedValueOnce(new TypeError('fetch failed')),
      () => upstream.mockResolvedValueOnce(new Response('oops')),
    ]) {
      fail();
      const response = await run();
      expect(response.ok).toBe(false);
      expect(response.headers.getSetCookie()).toEqual([]);
    }
  });

  it.each([
    ['로그인', login],
    ['가입', signUp],
    ['소셜 로그인', social],
    ['로그아웃', logout],
  ])('다른 사이트가 부른 %s 에는 붙이지 않는다', async (_, run) => {
    const response = await run('cross-site');
    expect(response.status).toBe(403);
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(upstream).not.toHaveBeenCalled();
  });

  it('모르는 제공자의 소셜 로그인(404)에도 붙이지 않는다', async () => {
    const response = await social('same-origin', 'unknown');
    expect(response.status).toBe(404);
    expect(response.headers.getSetCookie()).toEqual([]);
  });
});
