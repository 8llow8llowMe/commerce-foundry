import { WITHDRAWAL_MEMBER_HEADER } from '@cf/api-client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const GATEWAY = 'http://gateway.test';
const PATH = '/api/v1/members/me/withdrawal';
const REISSUE_PATH = '/api/v1/auth/token/reissue';
const UPSTREAM_CACHE = { 'Cache-Control': 'public, max-age=60' };
const RESULT = { withdrawable: true, blockers: [], socialProviders: [] };

vi.mock('@/lib/env', () => ({ gatewayUrl: 'http://gateway.test' }));

function envelope(dataBody: unknown, status = 200, resultCode: string | null = null) {
  return Response.json(
    {
      dataHeader: { success: status === 200, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    },
    { status, headers: UPSTREAM_CACHE },
  );
}

function request({
  cookie,
  suffix = '',
  method = 'GET',
  signal,
}: { cookie?: string; suffix?: string; method?: string; signal?: AbortSignal } = {}) {
  const headers = new Headers({ 'Accept-Language': 'en', Authorization: 'Bearer browser-input' });
  if (cookie) headers.set('Cookie', cookie);
  return new Request(`http://storefront.test${PATH}${suffix}`, { headers, method, signal });
}

describe('회원 탈퇴 미리보기 BFF', () => {
  const upstream = vi.fn<typeof fetch>();

  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset();
    vi.stubGlobal('fetch', upstream);
  });

  afterEach(() => vi.unstubAllGlobals());

  it('회원 쿠키로 고정된 GET 경로를 호출하고 응답 봉투를 비공개로 중계한다', async () => {
    const { GET } = await import('./route');
    const gatewayResponse = envelope(RESULT);
    const gatewayBody = await gatewayResponse.clone().json();
    gatewayResponse.headers.set('Set-Cookie', 'ignored=synthetic; Path=/');
    upstream.mockResolvedValueOnce(gatewayResponse);

    const response = await GET(request({ cookie: 'cf_at=member-access', suffix: '?memberId=42' }));

    expect(upstream).toHaveBeenCalledOnce();
    const [url, init] = upstream.mock.calls[0]!;
    expect(url).toBe(GATEWAY + PATH);
    expect(init).toMatchObject({ method: 'GET', cache: 'no-store' });
    expect(init?.body).toBeUndefined();
    const headers = new Headers(init?.headers);
    expect(headers.get('Authorization')).toBe('Bearer member-access');
    expect(headers.get('Accept-Language')).toBe('en');
    expect(headers.has('Cookie')).toBe(false);
    expect(response.status).toBe(200);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(response.headers.has('Set-Cookie')).toBe(false);
    expect(await response.json()).toEqual(gatewayBody);
  });

  it('탈퇴 실행(POST) 말고 쓰기 메서드를 노출하지 않으며 Next가 GET으로 연결하는 HEAD도 중계하지 않는다', async () => {
    const route = await import('./route');
    for (const method of ['PUT', 'PATCH', 'DELETE']) expect(route).not.toHaveProperty(method);
    const response = await route.GET(request({ method: 'HEAD', cookie: 'cf_rt=only-refresh' }));
    expect(response.status).toBe(405);
    expect(response.headers.get('Allow')).toBe('GET, POST, OPTIONS');
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(upstream).not.toHaveBeenCalled();
  });

  it('OPTIONS는 조회 가능한 메서드를 알려 주고 게이트웨이를 부르지 않는다', async () => {
    const { OPTIONS } = await import('./route');
    const response = OPTIONS();
    expect(response.status).toBe(204);
    expect(response.headers.get('Allow')).toBe('GET, POST, OPTIONS');
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(upstream).not.toHaveBeenCalled();
  });

  it.each([
    [401, 'SECURITY_001'],
    [403, 'SECURITY_005'],
    [404, 'AUTH_003'],
    [503, 'AUTH_065'],
  ] as const)('%i %s 오류 봉투도 비공개로 중계한다', async (status, code) => {
    const { GET } = await import('./route');
    upstream.mockResolvedValueOnce(envelope(null, status, code));
    const response = await GET(request());
    expect(response.status).toBe(status);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(await response.json()).toMatchObject({ dataHeader: { resultCode: code } });
    expect(upstream).toHaveBeenCalledOnce();
    expect(new Headers(upstream.mock.calls[0]?.[1]?.headers).has('Authorization')).toBe(false);
  });

  it('게이트웨이 연결 실패에서도 비공개 503을 돌려준다', async () => {
    const { GET } = await import('./route');
    upstream.mockRejectedValueOnce(new TypeError('connection unavailable'));
    const response = await GET(request({ cookie: 'cf_at=member-access' }));
    expect(response.status).toBe(503);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(await response.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_002' } });
  });

  it.each([
    { cookie: 'cf_rt=refresh-only', oldAccess: null, refresh: 'refresh-only' },
    {
      cookie: 'cf_at=expired; cf_rt=refresh-expired-access',
      oldAccess: 'expired',
      refresh: 'refresh-expired-access',
    },
  ])(
    'BFF가 만료된 세션을 재발급하고 같은 경로에 새 쿠키를 적용한다 ($refresh)',
    async ({ cookie, oldAccess, refresh }) => {
      const { GET } = await import('./route');
      if (oldAccess) upstream.mockResolvedValueOnce(envelope(null, 401, 'SECURITY_001'));
      upstream
        .mockResolvedValueOnce(
          envelope({ accessToken: 'next-access', refreshToken: 'next-refresh' }),
        )
        .mockResolvedValueOnce(envelope(RESULT));

      const controller = new AbortController();
      const response = await GET(request({ cookie, signal: controller.signal }));

      expect(
        upstream.mock.calls.map(([url, init]) => [
          url,
          init?.method,
          new Headers(init?.headers).get('Authorization'),
        ]),
      ).toEqual([
        ...(oldAccess ? [[GATEWAY + PATH, 'GET', `Bearer ${oldAccess}`]] : []),
        [GATEWAY + REISSUE_PATH, 'POST', null],
        [GATEWAY + PATH, 'GET', 'Bearer next-access'],
      ]);
      expect(upstream.mock.calls.at(-2)?.[1]?.body).toBe(JSON.stringify({ refreshToken: refresh }));
      const lookupSignals = upstream.mock.calls
        .filter(([url]) => url === GATEWAY + PATH)
        .map(([, init]) => init?.signal);
      const [lookupSignal] = lookupSignals;
      expect(lookupSignal).toBeInstanceOf(AbortSignal);
      expect(lookupSignal?.aborted).toBe(false);
      expect(lookupSignals.every((signal) => signal === lookupSignal)).toBe(true);
      controller.abort();
      expect(lookupSignal?.aborted).toBe(true);
      expect(response.status).toBe(200);
      expect(response.headers.get('Cache-Control')).toBe('private, no-store');
      expect(response.headers.getSetCookie()).toEqual([
        expect.stringMatching(/cf_at=next-access;.*HttpOnly/),
        expect.stringMatching(/cf_rt=next-refresh;.*HttpOnly/),
      ]);
      expect(await response.json()).toMatchObject({ dataBody: RESULT });
    },
  );

  it('재발급이 거절되면 최종 401을 중계하고 세션 쿠키를 지운다', async () => {
    const { GET } = await import('./route');
    upstream
      .mockResolvedValueOnce(envelope(null, 401, 'SECURITY_001'))
      .mockResolvedValueOnce(envelope(null, 400, 'AUTH_012'))
      .mockResolvedValueOnce(envelope(null, 401, 'SECURITY_001'));
    const response = await GET(request({ cookie: 'cf_at=expired; cf_rt=rejected-refresh' }));

    // 처음 요청 · 재발급 · 토큰 없이 한 번(#1944)
    expect(upstream).toHaveBeenCalledTimes(3);
    expect(response.status).toBe(401);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(response.headers.getSetCookie()).toEqual([
      expect.stringMatching(/cf_at=;.*Max-Age=0/),
      expect.stringMatching(/cf_rt=;.*Max-Age=0/),
    ]);
    expect(await response.json()).toMatchObject({ dataHeader: { resultCode: 'SECURITY_001' } });
  });

  describe('POST (탈퇴 실행)', () => {
    const access = `h.${Buffer.from(JSON.stringify({ sub: '1935' })).toString('base64url')}.s`;
    const withdraw = (cookie: string, site = 'same-origin') =>
      new Request(`http://storefront.test${PATH}?memberId=42`, {
        method: 'POST',
        headers: { Cookie: cookie, 'Sec-Fetch-Site': site, [WITHDRAWAL_MEMBER_HEADER]: '1935' },
        body: JSON.stringify({ currentPassword: 'FixturePassword1935' }),
      });

    it('쿠키의 refresh를 실어 보내고 성공하면 인증 쿠키와 비회원 상담 자격을 지운다', async () => {
      const { POST } = await import('./route');
      upstream.mockResolvedValueOnce(envelope({ withdrawnAt: '2026-12-28T00:00:00Z' }));
      const response = await POST(withdraw(`cf_at=${access}; cf_rt=member-refresh`));

      expect(upstream).toHaveBeenCalledOnce();
      const [url, init] = upstream.mock.calls[0]!;
      expect(url).toBe(GATEWAY + PATH);
      expect(JSON.parse(init?.body as string)).toEqual({
        currentPassword: 'FixturePassword1935',
        refreshToken: 'member-refresh',
      });
      expect(response.status).toBe(200);
      expect(response.headers.get('Cache-Control')).toBe('private, no-store');
      expect(response.headers.getSetCookie()).toEqual([
        expect.stringMatching(/^cf_at=;.*Max-Age=0/),
        expect.stringMatching(/^cf_rt=;.*Max-Age=0/),
        expect.stringMatching(/^cf_gs=;.*Max-Age=0/),
      ]);
    });

    it('실패하면 쿠키를 지우지 않고, 다른 origin은 게이트웨이를 부르지 않는다', async () => {
      const { POST } = await import('./route');
      const crossSite = await POST(withdraw('cf_at=member-access', 'cross-site'));
      expect(crossSite.status).toBe(403);
      expect(upstream).not.toHaveBeenCalled();

      upstream.mockResolvedValueOnce(envelope(null, 503, 'AUTH_071'));
      const response = await POST(withdraw(`cf_at=${access}; cf_rt=member-refresh`));
      expect(response.status).toBe(503);
      expect(response.headers.get('Cache-Control')).toBe('private, no-store');
      expect(response.headers.getSetCookie()).toEqual([]);
    });
  });
});
