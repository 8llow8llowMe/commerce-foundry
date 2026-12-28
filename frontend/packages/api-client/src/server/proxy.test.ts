import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AuthCookieConfig } from './cookies';
import { createProxyHandler } from './proxy';
import { REISSUE_PATH } from './reissue';

const GATEWAY = 'http://gateway.test:8000';
const COOKIES: AuthCookieConfig = {
  accessName: 'cf_at',
  refreshName: 'cf_rt',
  accessMaxAgeSec: 1800,
  refreshMaxAgeSec: 1209600,
  secure: false,
};

const envelope = (
  status: number,
  success: boolean,
  body: unknown = null,
  code: string | null = null,
) =>
  new Response(
    JSON.stringify({
      dataHeader: { success, resultCode: code, resultMessage: null, fieldErrors: null },
      dataBody: body,
    }),
    { status, headers: { 'content-type': 'application/json' } },
  );

const unauthorized = () => envelope(401, false, null, 'SECURITY_001');

const request = (path: string, init: RequestInit & { cookie?: string } = {}) => {
  const headers = new Headers(init.headers);
  if (init.cookie) headers.set('cookie', init.cookie);
  return new Request(`http://localhost:3000${path}`, { ...init, headers });
};

const urlOf = (input: RequestInfo | URL) => (typeof input === 'string' ? input : input.toString());
const authOf = (init?: RequestInit) => new Headers(init?.headers).get('authorization');

describe('createProxyHandler', () => {
  it('/api/v1 밖 경로는 게이트웨이로 보내지 않고 BFF_001 404 다', async () => {
    const fetchImpl = vi.fn<typeof fetch>();
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(request('/api/internal/x'));

    expect(res.status).toBe(404);
    expect(await res.json()).toMatchObject({
      dataHeader: { success: false, resultCode: 'BFF_001' },
    });
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it.each([
    '/api/v1/auth/login',
    '/api/v1/auth/admin/login',
    '/api/v1/auth/token/reissue',
    '/api/v1/auth/logout',
    '/api/v1/auth/sign-up',
    '/api/v1/auth/admin/login/',
    '/api/v1/AUTH/Admin/Login',
    '/api/v1/auth/admin%2Flogin',
    '/api/v1/auth//login',
    '/api/v1/auth/login;x',
    '/api/v1/auth/%E0%A4%A',
    '/api/v1/auth/oauth/kakao/login',
    '/api/v1/auth/oauth/naver/login/',
    '/api/v1/auth/OAuth/Kakao/Login',
    '/api/v1/auth/oauth/unknown/login',
    '/api/v1/auth/oauth%2Fnaver%2Flogin',
    '/api/v1/auth/oauth/kakao;x/login',
    '/api/v1/auth/oauth;a/naver;b/login;c',
    '/api/v1/auth;x/sign-up',
    '/api/v1/auth/token;x/reissue',
    '/api/v1/auth/admin;x/login;y/',
    '/api/v1/auth/admin/login/otp',
    '/api/v1/auth/Admin/Login/OTP/',
    '/api/v1/auth/admin/login%2Fotp',
    '/api/v1/auth/x/..%2Flogin',
    '/api/v1/auth/x%2F..%2Flogin',
    '/api/v1/auth/admin%5Clogin',
    '/api/v1/auth/x/..;y%2Flogin',
    '/api/v1/auth/login;a%5Cx',
    '/api/v1/auth/login;x%2Fy',
    '/api/v1/auth/login%3Ba%5Cx',
    '/api/v1/auth/token/reissue;%5Cx',
    '/api/v1/auth/x;a%5C..%5Clogin',
    '/api/v1/auth/x;a%2F..%2Flogin',
  ])(
    '토큰을 주는 인증 경로 %s 는 전용 핸들러만 받는다 — 게이트웨이로 보내지 않고 BFF_001 404 다',
    async (path) => {
      const fetchImpl = vi.fn<typeof fetch>();
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(
        request(path, { method: 'POST', headers: { 'sec-fetch-site': 'same-origin' } }),
      );

      expect(res.status).toBe(404);
      expect(fetchImpl).not.toHaveBeenCalled();
    },
  );

  it.each([
    '/api/v1/products/a%5Cb',
    '/api/v1/products/a%2Fb',
    '/api/v1/coupons/A..B',
    '/api/v1/coupons/50%25',
    '/api/v1/pages/v1.2',
    '/api/v1/auth/login-history',
    '/api/v1/support/guest-sessions/x',
  ])('전용 경로가 아닌 %s 는 특수한 문자가 있어도 그대로 중계한다', async (path) => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true));
    const handler = createProxyHandler({
      gatewayUrl: GATEWAY,
      cookies: COOKIES,
      fetch: fetchImpl,
    });

    expect((await handler(request(path))).status).toBe(200);
    expect(fetchImpl.mock.calls[0]![0]).toBe(`${GATEWAY}${path}`);
  });

  it.each([
    '/api/v1/members/me/withdrawal',
    '/api/v1/members/me/withdrawal/',
    '/api/v1/members/me/%77ithdrawal',
    '/api/v1/members/me%2Fwithdrawal',
    '/api/v1/members/me/withdrawal;x',
    '/api/v1/members;a/me/withdrawal',
    '/api/v1/members//me/withdrawal',
    '/api/v1/members/x%2F..%2Fme/withdrawal',
    '/api/v1/members/Me/Withdrawal',
  ])('회원 탈퇴 %s 는 POST 만 막고 미리보기(GET)는 중계한다', async (path) => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true));
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(
      request(path, { method: 'POST', headers: { 'sec-fetch-site': 'same-origin' } }),
    );
    expect(res.status).toBe(404);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_001' } });
    expect(fetchImpl).not.toHaveBeenCalled();

    expect((await handler(request(path))).status).toBe(200);
    expect(fetchImpl).toHaveBeenCalledOnce();
  });

  it('소셜 인가 URL 발급(GET authorize-url)은 토큰을 주지 않으므로 일반 프록시가 중계한다', async () => {
    const issued = { authorizeUrl: 'https://provider.test/authorize', state: 's', verifier: 'v' };
    const upstream = envelope(200, true, issued);
    // BE 는 state · verifier 응답을 캐시하지 않게 한다 — 중계 응답에도 남아야 한다
    upstream.headers.set('cache-control', 'no-store');
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(upstream);
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(request('/api/v1/auth/oauth/kakao/authorize-url'));

    expect(res.status).toBe(200);
    expect(urlOf(fetchImpl.mock.calls[0]![0])).toBe(
      `${GATEWAY}/api/v1/auth/oauth/kakao/authorize-url`,
    );
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect((await res.json()).dataBody).toEqual(issued);
  });

  it('경로·쿼리·메서드·본문을 유지하고, 허용 헤더만 넘기고, 쿠키를 Authorization 으로 바꾼다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true, { ok: 1 }));
    const handler = createProxyHandler({
      gatewayUrl: `${GATEWAY}/`,
      cookies: COOKIES,
      fetch: fetchImpl,
    });

    const res = await handler(
      request('/api/v1/orders?page=0', {
        method: 'POST',
        body: '{"qty":1}',
        cookie: 'cf_at=access-1; cf_rt=refresh-1; other=x',
        headers: {
          'content-type': 'application/json',
          'idempotency-key': 'key-1',
          'accept-language': 'ko-KR',
          authorization: 'Bearer forged',
          'x-forwarded-for': '1.2.3.4',
          'x-real-ip': '203.0.113.7',
        },
      }),
    );

    expect(res.status).toBe(200);
    const [url, init] = fetchImpl.mock.calls[0]!;
    expect(urlOf(url)).toBe(`${GATEWAY}/api/v1/orders?page=0`);
    expect(init?.method).toBe('POST');
    expect(new TextDecoder().decode(init?.body as ArrayBuffer)).toBe('{"qty":1}');
    const headers = new Headers(init?.headers);
    expect(headers.get('authorization')).toBe('Bearer access-1');
    expect(headers.get('content-type')).toBe('application/json');
    expect(headers.get('idempotency-key')).toBe('key-1');
    expect(headers.get('accept-language')).toBe('ko-KR');
    expect(headers.has('cookie')).toBe(false);
    // 브라우저가 보낸 X-Forwarded-For 는 버리고, 앞단이 정한 클라이언트 IP 한 값으로 덮어쓴다
    expect(headers.get('x-forwarded-for')).toBe('203.0.113.7');
    expect(headers.has('x-real-ip')).toBe(false);
  });

  it('클라이언트 IP 를 모르면(헤더 없음 · 끔) 브라우저가 보낸 X-Forwarded-For 도 넘기지 않는다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true, []));
    const forged = { 'x-forwarded-for': '1.2.3.4', 'x-real-ip': '203.0.113.7' };

    await createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl })(
      request('/api/v1/products', { headers: { 'x-forwarded-for': '1.2.3.4' } }),
    );
    await createProxyHandler({
      gatewayUrl: GATEWAY,
      cookies: COOKIES,
      fetch: fetchImpl,
      clientIpHeader: null,
    })(request('/api/v1/products', { headers: forged }));

    for (const [, init] of fetchImpl.mock.calls) {
      expect(new Headers(init?.headers).has('x-forwarded-for')).toBe(false);
    }
  });

  it('access 쿠키가 없으면 Authorization 을 붙이지 않는다 (클라이언트가 보낸 값도 버린다)', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true, []));
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    await handler(request('/api/v1/products', { headers: { authorization: 'Bearer forged' } }));

    expect(authOf(fetchImpl.mock.calls[0]![1])).toBeNull();
  });

  it('게이트웨이 응답의 Set-Cookie 는 버리고 상태·본문은 그대로 중계한다', async () => {
    const upstream = envelope(404, false, null, 'ORDER_001');
    upstream.headers.append('set-cookie', 'leak=1');
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(upstream);
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(request('/api/v1/orders/1'));

    expect(res.status).toBe(404);
    expect(res.headers.getSetCookie()).toEqual([]);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'ORDER_001' } });
  });

  it('429 는 재발급·재시도 없이 Retry-After 와 함께 그대로 중계하고 쿠키를 건드리지 않는다', async () => {
    const upstream = envelope(429, false, null, 'GATEWAY_006');
    upstream.headers.set('retry-after', '3');
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(upstream);
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(
      request('/api/v1/carts/me/items', {
        method: 'POST',
        body: '{}',
        headers: { 'sec-fetch-site': 'same-origin' },
        cookie: 'cf_at=access-1; cf_rt=refresh-1',
      }),
    );

    expect(res.status).toBe(429);
    expect(res.headers.get('retry-after')).toBe('3');
    expect(res.headers.getSetCookie()).toEqual([]);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'GATEWAY_006' } });
  });

  it('401 이면 재발급 후 새 토큰으로 한 번 재시도하고 새 쿠키를 심는다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
      if (urlOf(input).endsWith(REISSUE_PATH)) {
        expect(JSON.parse(init?.body as string)).toEqual({ refreshToken: 'refresh-1' });
        return envelope(200, true, { accessToken: 'access-2', refreshToken: 'refresh-2' });
      }
      return authOf(init) === 'Bearer access-2' ? envelope(200, true, { id: 1 }) : unauthorized();
    });
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(
      request('/api/v1/members/me', { cookie: 'cf_at=access-1; cf_rt=refresh-1' }),
    );

    expect(res.status).toBe(200);
    expect(fetchImpl).toHaveBeenCalledTimes(3);
    expect(res.headers.getSetCookie()).toEqual([
      'cf_at=access-2; Path=/; HttpOnly; SameSite=Lax; Max-Age=1800',
      'cf_rt=refresh-2; Path=/; HttpOnly; SameSite=Lax; Max-Age=1209600',
    ]);
  });

  it('재발급 응답에 수명(*ExpiresIn)이 있으면 쿠키 수명으로 쓴다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
      if (urlOf(input).endsWith(REISSUE_PATH)) {
        return envelope(200, true, {
          accessToken: 'access-life',
          accessTokenExpiresIn: 900,
          refreshToken: 'refresh-life-2',
          refreshTokenExpiresIn: 3600,
        });
      }
      return authOf(init) === 'Bearer access-life'
        ? envelope(200, true, { id: 1 })
        : unauthorized();
    });
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(
      request('/api/v1/members/me', { cookie: 'cf_at=old; cf_rt=refresh-life-1' }),
    );

    expect(res.headers.getSetCookie()).toEqual([
      'cf_at=access-life; Path=/; HttpOnly; SameSite=Lax; Max-Age=900',
      'cf_rt=refresh-life-2; Path=/; HttpOnly; SameSite=Lax; Max-Age=3600',
    ]);
  });

  it('재발급이 실패하면 인증 쿠키를 지우고 401 을 그대로 돌려준다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async (input) =>
      urlOf(input).endsWith(REISSUE_PATH)
        ? envelope(401, false, null, 'SECURITY_002')
        : unauthorized(),
    );
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(request('/api/v1/members/me', { cookie: 'cf_at=a; cf_rt=r' }));

    expect(res.status).toBe(401);
    // 처음 요청 · 재발급 · 토큰 없이 한 번(#1944)
    expect(fetchImpl).toHaveBeenCalledTimes(3);
    expect(res.headers.getSetCookie()).toEqual([
      'cf_at=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
      'cf_rt=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
    ]);
  });

  it('refresh 쿠키가 없으면 재발급하지 않고 401 을 중계한다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async () => unauthorized());
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(request('/api/v1/members/me', { cookie: 'cf_at=a' }));

    expect(res.status).toBe(401);
    for (const [input] of fetchImpl.mock.calls) expect(urlOf(input)).not.toContain(REISSUE_PATH);
  });

  describe('끝난 세션의 GET 은 토큰 없이 한 번 다시 보낸다 (#1944)', () => {
    const CLEAR_ACCESS = 'cf_at=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0';
    const CLEAR_REFRESH = 'cf_rt=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0';
    const BOTH = [CLEAR_ACCESS, CLEAR_REFRESH];
    const revoked = () => envelope(401, false, null, 'SECURITY_004');
    const codeOf = async (res: Response) => (await res.json()).dataHeader.resultCode;

    /** 토큰이 붙으면 경로와 상관없이 401(게이트웨이 규칙), 없으면 `guest` 의 답, 재발급은 `reissue` 의 답 */
    const setup = (guest: () => Response | Promise<Response>, reissue = revoked) => {
      const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
        if (urlOf(input).endsWith(REISSUE_PATH)) return reissue();
        return authOf(init) ? revoked() : guest();
      });
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });
      const sent = () =>
        fetchImpl.mock.calls
          .filter(([input]) => !urlOf(input).endsWith(REISSUE_PATH))
          .map(([, init]) => authOf(init));
      return { handler, fetchImpl, sent };
    };

    it.each([
      ['재발급 거절', 'cf_at=a; cf_rt=ended-1', BOTH],
      ['refresh 쿠키 없음', 'cf_at=a', [CLEAR_ACCESS]],
    ])('%s — 공개 조회는 비회원의 답을 주고 쿠키를 지운다', async (_, cookie, cleared) => {
      const { handler, fetchImpl, sent } = setup(() => envelope(200, true, { contents: ['p'] }));
      const res = await handler(request('/api/v1/products?page=1', { cookie }));

      expect(res.status).toBe(200);
      expect(await res.json()).toMatchObject({ dataBody: { contents: ['p'] } });
      expect(sent()).toEqual(['Bearer a', null]);
      expect(urlOf(fetchImpl.mock.lastCall![0])).toBe(`${GATEWAY}/api/v1/products?page=1`);
      expect(res.headers.getSetCookie()).toEqual(cleared);
      // 쿠키를 바꾸는 응답은 공유 캐시에 남기지 않는다
      expect(res.headers.get('cache-control')).toBe('private, no-store');
    });

    it.each([
      ['재발급 거절', 'cf_at=a; cf_rt=ended-2', BOTH],
      ['refresh 쿠키 없음', 'cf_at=a', [CLEAR_ACCESS]],
    ])('%s — 비회원도 401 이면 처음 받은 401 을 그대로 준다', async (_, cookie, cleared) => {
      const { handler, sent } = setup(unauthorized);
      const res = await handler(request('/api/v1/members/me', { cookie }));

      expect(res.status).toBe(401);
      expect(await codeOf(res)).toBe('SECURITY_004');
      expect(sent()).toEqual(['Bearer a', null]);
      expect(res.headers.getSetCookie()).toEqual(cleared);
    });

    it('비회원의 답이 다른 오류면 그 오류를 준다 — 더 보내지 않는다', async () => {
      const { handler, sent } = setup(() => envelope(404, false, null, 'PRODUCT_001'));
      const res = await handler(
        request('/api/v1/products/9', { cookie: 'cf_at=a; cf_rt=ended-3' }),
      );

      expect(res.status).toBe(404);
      expect(await codeOf(res)).toBe('PRODUCT_001');
      expect(sent()).toHaveLength(2);
    });

    it.each([
      ['재발급 거절', 'cf_at=a; cf_rt=ended-4', BOTH],
      ['refresh 쿠키 없음', 'cf_at=a', [CLEAR_ACCESS]],
    ])('%s — 쓰기 요청은 다시 보내지 않는다', async (_, cookie, cleared) => {
      for (const method of ['POST', 'PUT', 'PATCH', 'DELETE']) {
        const { handler, sent } = setup(() => envelope(200, true));
        const res = await handler(
          request('/api/v1/carts/items', {
            method,
            cookie,
            headers: { 'sec-fetch-site': 'same-origin' },
          }),
        );
        expect(res.status).toBe(401);
        expect(sent()).toEqual(['Bearer a']);
        expect(res.headers.getSetCookie()).toEqual(cleared);
      }
    });

    it('재발급이 일시 장애면 비회원으로 바꾸지 않고 쿠키도 지우지 않는다 (BFF_002 503)', async () => {
      const { handler, sent } = setup(
        () => envelope(200, true),
        () => envelope(503, false, null, 'GATEWAY_002'),
      );
      const res = await handler(request('/api/v1/products', { cookie: 'cf_at=a; cf_rt=busy-1' }));

      expect(res.status).toBe(503);
      expect(await codeOf(res)).toBe('BFF_002');
      expect(sent()).toEqual(['Bearer a']);
      expect(res.headers.getSetCookie()).toEqual([]);
    });

    it('401 이 아닌 오류와 정상 응답은 다시 보내지 않고 쿠키도 그대로 둔다', async () => {
      for (const status of [200, 403, 404, 429, 503]) {
        const fetchImpl = vi.fn<typeof fetch>(async () => envelope(status, status === 200));
        const handler = createProxyHandler({
          gatewayUrl: GATEWAY,
          cookies: COOKIES,
          fetch: fetchImpl,
        });
        const res = await handler(request('/api/v1/products', { cookie: 'cf_at=a' }));
        expect(res.status).toBe(status);
        expect(fetchImpl).toHaveBeenCalledTimes(1);
        expect(res.headers.getSetCookie()).toEqual([]);
      }
    });

    // Next 의 fetch 는 GET 응답 본문을 둘로 갈라 한쪽만 준다 — 그 한쪽의 cancel() 은 끝나지 않는다
    const split = (response: Response) => {
      const [half] = response.body!.tee();
      return new Response(half, { status: response.status, headers: response.headers });
    };

    it.each([
      ['재발급 성공', 'cf_at=a; cf_rt=split-1', 200],
      ['재발급 거절', 'cf_at=a; cf_rt=split-2', 200],
      ['refresh 쿠키 없음', 'cf_at=a', 200],
      ['회원 전용', 'cf_at=a; cf_rt=split-3', 401],
    ])(
      '본문이 갈라진 응답이어도 멈추지 않는다 — %s',
      async (name, cookie, status) => {
        const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
          if (urlOf(input).endsWith(REISSUE_PATH)) {
            return name === '재발급 성공'
              ? envelope(200, true, { accessToken: 'new', refreshToken: 'split-next' })
              : revoked();
          }
          const allowed = authOf(init) === 'Bearer new' || (!authOf(init) && status === 200);
          return split(allowed ? envelope(200, true) : revoked());
        });
        const handler = createProxyHandler({
          gatewayUrl: GATEWAY,
          cookies: COOKIES,
          fetch: fetchImpl,
        });
        const res = await handler(request('/api/v1/products', { cookie }));
        expect(res.status).toBe(status);
        expect(await res.json()).toHaveProperty('dataHeader');
      },
      2000,
    );

    it.each([
      ['재발급 거절', 'cf_at=a; cf_rt=ended-5', BOTH],
      ['refresh 쿠키 없음', 'cf_at=a', [CLEAR_ACCESS]],
    ])(
      '%s — 다시 보내다 연결 실패하면 처음 401 과 쿠키 삭제를 준다',
      async (_, cookie, cleared) => {
        const { handler, sent } = setup(() => Promise.reject(new TypeError('fetch failed')));
        const res = await handler(request('/api/v1/products', { cookie }));
        expect(res.status).toBe(401);
        expect(await codeOf(res)).toBe('SECURITY_004');
        expect(sent()).toEqual(['Bearer a', null]);
        expect(res.headers.getSetCookie()).toEqual(cleared);
      },
    );

    it('인증 쿠키가 없던 요청의 401 은 다시 보내지 않고 쿠키도 건드리지 않는다', async () => {
      const { handler, sent } = setup(unauthorized);
      const res = await handler(request('/api/v1/members/me', { cookie: 'cf_gs=guest' }));
      expect(res.status).toBe(401);
      expect(sent()).toEqual([null]);
      expect(res.headers.getSetCookie()).toEqual([]);
    });
  });

  it('같은 refresh 토큰의 동시 401 은 재발급을 한 번만 보낸다', async () => {
    let reissueCalls = 0;
    const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
      if (urlOf(input).endsWith(REISSUE_PATH)) {
        reissueCalls += 1;
        await new Promise((resolve) => setTimeout(resolve, 10));
        return envelope(200, true, { accessToken: 'access-9', refreshToken: 'refresh-9' });
      }
      return authOf(init) === 'Bearer access-9' ? envelope(200, true, {}) : unauthorized();
    });
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });
    const cookie = 'cf_at=old; cf_rt=refresh-shared';

    const [a, b] = await Promise.all([
      handler(request('/api/v1/a', { cookie })),
      handler(request('/api/v1/b', { cookie })),
    ]);

    expect([a.status, b.status]).toEqual([200, 200]);
    expect(reissueCalls).toBe(1);
  });

  it('게이트웨이 연결 실패는 BFF_002 503 이다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockRejectedValue(new TypeError('fetch failed'));
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(request('/api/v1/products'));

    expect(res.status).toBe(503);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_002' } });
  });

  it('재발급 성공 뒤 재시도가 연결 실패해도 새 쿠키는 심는다 (회전된 refresh 를 잃지 않는다)', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
      if (urlOf(input).endsWith(REISSUE_PATH)) {
        return envelope(200, true, { accessToken: 'access-3', refreshToken: 'refresh-3' });
      }
      if (authOf(init) === 'Bearer access-3') throw new TypeError('fetch failed');
      return unauthorized();
    });
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

    const res = await handler(
      request('/api/v1/members/me', { cookie: 'cf_at=a; cf_rt=refresh-x' }),
    );

    expect(res.status).toBe(503);
    expect(res.headers.getSetCookie()).toEqual([
      'cf_at=access-3; Path=/; HttpOnly; SameSite=Lax; Max-Age=1800',
      'cf_rt=refresh-3; Path=/; HttpOnly; SameSite=Lax; Max-Age=1209600',
    ]);
  });

  describe('access 쿠키 없이 refresh 만 있으면 보내기 전에 재발급한다', () => {
    const xffOf = (init?: RequestInit) => new Headers(init?.headers).get('x-forwarded-for');

    it('쓰기 요청이 토큰 없이 가지 않는다 — 재발급 → 새 토큰으로 한 번 보내고 새 쿠키를 심는다', async () => {
      const fetchImpl = vi.fn<typeof fetch>(async (input) =>
        urlOf(input).endsWith(REISSUE_PATH)
          ? envelope(200, true, { accessToken: 'access-pre', refreshToken: 'refresh-pre-2' })
          : envelope(200, true, {}),
      );
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(
        request('/api/v1/carts/me/items', {
          method: 'POST',
          body: '{}',
          cookie: 'cf_rt=refresh-pre',
          headers: { 'sec-fetch-site': 'same-origin', 'x-real-ip': '203.0.113.7' },
        }),
      );

      expect(res.status).toBe(200);
      expect(fetchImpl).toHaveBeenCalledTimes(2);
      const [[reissueUrl, reissueInit], [targetUrl, targetInit]] = fetchImpl.mock.calls as [
        Parameters<typeof fetch>,
        Parameters<typeof fetch>,
      ];
      expect(urlOf(reissueUrl)).toBe(`${GATEWAY}${REISSUE_PATH}`);
      expect(urlOf(targetUrl)).toBe(`${GATEWAY}/api/v1/carts/me/items`);
      expect(authOf(targetInit)).toBe('Bearer access-pre');
      // 재발급 요청도 같은 클라이언트 IP 를 싣는다
      expect(xffOf(reissueInit)).toBe('203.0.113.7');
      expect(xffOf(targetInit)).toBe('203.0.113.7');
      expect(res.headers.getSetCookie()).toEqual([
        'cf_at=access-pre; Path=/; HttpOnly; SameSite=Lax; Max-Age=1800',
        'cf_rt=refresh-pre-2; Path=/; HttpOnly; SameSite=Lax; Max-Age=1209600',
      ]);
    });

    it('새 토큰이 401 이어도 다시 재발급하지 않고 중계한다', async () => {
      const fetchImpl = vi.fn<typeof fetch>(async (input) =>
        urlOf(input).endsWith(REISSUE_PATH)
          ? envelope(200, true, { accessToken: 'access-p401', refreshToken: 'refresh-p401-2' })
          : unauthorized(),
      );
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(request('/api/v1/members/me', { cookie: 'cf_rt=refresh-p401' }));

      expect(res.status).toBe(401);
      expect(fetchImpl).toHaveBeenCalledTimes(2);
    });

    it('같은 refresh 의 동시 요청은 재발급을 한 번만 보내고, 토큰 없는 요청은 하나도 없다', async () => {
      let reissueCalls = 0;
      const fetchImpl = vi.fn<typeof fetch>(async (input) => {
        if (urlOf(input).endsWith(REISSUE_PATH)) {
          reissueCalls += 1;
          await new Promise((resolve) => setTimeout(resolve, 10));
          return envelope(200, true, { accessToken: 'access-cc', refreshToken: 'refresh-cc-2' });
        }
        return envelope(200, true, {});
      });
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });
      const cookie = 'cf_rt=refresh-concurrent';
      const write = (path: string) =>
        request(path, {
          method: 'POST',
          body: '{}',
          cookie,
          headers: { 'sec-fetch-site': 'same-origin' },
        });

      const results = await Promise.all([
        handler(write('/api/v1/carts/me/items')),
        handler(write('/api/v1/carts/me/merge')),
        handler(request('/api/v1/carts/me', { cookie })),
      ]);

      expect(results.map((r) => r.status)).toEqual([200, 200, 200]);
      expect(reissueCalls).toBe(1);
      const targets = fetchImpl.mock.calls.filter(([url]) => !urlOf(url).endsWith(REISSUE_PATH));
      expect(targets.map(([, init]) => authOf(init))).toEqual([
        'Bearer access-cc',
        'Bearer access-cc',
        'Bearer access-cc',
      ]);
    });

    it('재발급이 거절되면 쿠키를 지우고 비로그인으로 보낸다', async () => {
      const fetchImpl = vi.fn<typeof fetch>(async (input) =>
        urlOf(input).endsWith(REISSUE_PATH)
          ? envelope(401, false, null, 'SECURITY_002')
          : envelope(200, true, []),
      );
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(request('/api/v1/products', { cookie: 'cf_rt=refresh-dead' }));

      expect(res.status).toBe(200);
      expect(fetchImpl).toHaveBeenCalledTimes(2);
      expect(authOf(fetchImpl.mock.calls[1]![1])).toBeNull();
      expect(res.headers.getSetCookie()).toEqual([
        'cf_at=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
        'cf_rt=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
      ]);
    });

    it('재발급이 일시 장애면 요청을 보내지 않고 쿠키도 지우지 않는다 (BFF_002 503)', async () => {
      const fetchImpl = vi.fn<typeof fetch>(async (input) =>
        urlOf(input).endsWith(REISSUE_PATH)
          ? envelope(503, false, null, 'GATEWAY_002')
          : envelope(200, true, {}),
      );
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(
        request('/api/v1/orders', {
          method: 'POST',
          body: '{}',
          cookie: 'cf_rt=refresh-down',
          headers: { 'sec-fetch-site': 'same-origin' },
        }),
      );

      expect(res.status).toBe(503);
      expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_002' } });
      expect(fetchImpl).toHaveBeenCalledTimes(1);
      expect(res.headers.getSetCookie()).toEqual([]);
    });
  });

  describe('재발급 실패 분류 — 일시 장애로는 세션을 지우지 않는다', () => {
    it.each([
      ['재발급 5xx', 'r-5xx', () => envelope(503, false, null, 'GATEWAY_002')],
      ['재발급 응답이 봉투가 아님', 'r-html', () => new Response('<html>', { status: 200 })],
      ['재발급 성공인데 토큰이 없음', 'r-empty', () => envelope(200, true, {})],
    ])('%s → 쿠키를 지우지 않고 BFF_002 503', async (_, refresh, make) => {
      const fetchImpl = vi.fn<typeof fetch>(async (input) =>
        urlOf(input).endsWith(REISSUE_PATH) ? make() : unauthorized(),
      );
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(
        request('/api/v1/members/me', { cookie: `cf_at=a; cf_rt=${refresh}` }),
      );

      expect(res.status).toBe(503);
      expect(res.headers.getSetCookie()).toEqual([]);
      expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_002' } });
    });

    it('재발급 연결 실패 → 쿠키를 지우지 않고 BFF_002 503', async () => {
      const fetchImpl = vi.fn<typeof fetch>(async (input) => {
        if (urlOf(input).endsWith(REISSUE_PATH)) throw new TypeError('fetch failed');
        return unauthorized();
      });
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(request('/api/v1/members/me', { cookie: 'cf_at=a; cf_rt=r-net' }));

      expect(res.status).toBe(503);
      expect(res.headers.getSetCookie()).toEqual([]);
    });
  });

  describe('재발급 직후 옛 refresh 로 온 요청', () => {
    afterEach(() => {
      vi.useRealTimers();
    });

    const rotatingGateway = () => {
      let issued = 0;
      const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
        if (urlOf(input).endsWith(REISSUE_PATH)) {
          issued += 1;
          // 회전형 refresh: 같은 값으로 두 번째 재발급은 거절된다.
          if (issued > 1) return envelope(401, false, null, 'SECURITY_002');
          return envelope(200, true, { accessToken: 'access-new', refreshToken: 'refresh-new' });
        }
        return authOf(init) === 'Bearer access-new' ? envelope(200, true, {}) : unauthorized();
      });
      return { fetchImpl, reissueCount: () => issued };
    };

    it('유예 시간 안이면 방금 받은 토큰 쌍을 다시 써서 로그아웃시키지 않는다', async () => {
      const { fetchImpl, reissueCount } = rotatingGateway();
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });
      const cookie = 'cf_at=old; cf_rt=refresh-rotating';

      const first = await handler(request('/api/v1/a', { cookie }));
      const second = await handler(request('/api/v1/b', { cookie }));

      expect([first.status, second.status]).toEqual([200, 200]);
      expect(reissueCount()).toBe(1);
      expect(second.headers.getSetCookie()[0]).toContain('cf_at=access-new');
    });

    it('유예 시간이 지나면 다시 재발급한다', async () => {
      vi.useFakeTimers({ toFake: ['Date'] });
      const { fetchImpl, reissueCount } = rotatingGateway();
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });
      const cookie = 'cf_at=old; cf_rt=refresh-expiring';

      await handler(request('/api/v1/a', { cookie }));
      vi.setSystemTime(Date.now() + 31_000);
      const late = await handler(request('/api/v1/b', { cookie }));

      expect(reissueCount()).toBe(2);
      expect(late.status).toBe(401);
    });
  });

  describe('CSRF — 안전하지 않은 메서드는 같은 origin 요청만 받는다', () => {
    it.each(['cross-site', 'same-site', 'none'])(
      'POST + Sec-Fetch-Site: %s → BFF_003 403, 게이트웨이를 부르지 않는다',
      async (site) => {
        const fetchImpl = vi.fn<typeof fetch>();
        const handler = createProxyHandler({
          gatewayUrl: GATEWAY,
          cookies: COOKIES,
          fetch: fetchImpl,
        });

        const res = await handler(
          request('/api/v1/orders', {
            method: 'POST',
            body: '{}',
            cookie: 'cf_at=a',
            headers: { 'sec-fetch-site': site },
          }),
        );

        expect(res.status).toBe(403);
        expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_003' } });
        expect(fetchImpl).not.toHaveBeenCalled();
      },
    );

    it('Sec-Fetch-Site 가 없으면 Origin 으로 판단한다', async () => {
      const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true, {}));
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const foreign = await handler(
        request('/api/v1/orders', {
          method: 'DELETE',
          headers: { origin: 'https://evil.test' },
        }),
      );
      const own = await handler(
        request('/api/v1/orders', {
          method: 'DELETE',
          headers: { origin: 'http://localhost:3000' },
        }),
      );

      expect(foreign.status).toBe(403);
      expect(own.status).toBe(200);
    });

    it('같은 origin POST 와 cross-site GET 은 통과한다', async () => {
      const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true, {}));
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
      });

      const post = await handler(
        request('/api/v1/orders', {
          method: 'POST',
          body: '{}',
          headers: { 'sec-fetch-site': 'same-origin' },
        }),
      );
      const get = await handler(
        request('/api/v1/products', { headers: { 'sec-fetch-site': 'cross-site' } }),
      );

      expect([post.status, get.status]).toEqual([200, 200]);
    });
  });

  describe('refresh 쿠키가 없는 설정(어드민)', () => {
    const ADMIN_COOKIES: AuthCookieConfig = {
      accessName: 'cf_admin_at',
      refreshName: null,
      accessMaxAgeSec: 1800,
      secure: false,
    };

    it('401 이어도 재발급하지 않고 그대로 중계한다 — 같은 이름의 refresh 쿠키가 있어도 보지 않는다', async () => {
      const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(unauthorized());
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: ADMIN_COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(
        request('/api/v1/admin/stocks', { cookie: 'cf_admin_at=expired; cf_rt=refresh-1' }),
      );

      expect(res.status).toBe(401);
      expect(fetchImpl).toHaveBeenCalledTimes(1);
      expect(urlOf(fetchImpl.mock.calls[0]![0])).not.toContain(REISSUE_PATH);
      expect(authOf(fetchImpl.mock.calls[0]![1])).toBe('Bearer expired');
      expect(res.headers.getSetCookie()).toEqual([]);
    });

    it('access 쿠키가 없으면 토큰 없이 보낸다', async () => {
      const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(unauthorized());
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: ADMIN_COOKIES,
        fetch: fetchImpl,
      });

      const res = await handler(request('/api/v1/admin/stocks'));

      expect(res.status).toBe(401);
      expect(fetchImpl).toHaveBeenCalledTimes(1);
      expect(authOf(fetchImpl.mock.calls[0]![1])).toBeNull();
    });
  });
});

describe('createProxyHandler — 동료 OTP 복구(#428, 어드민 쿠키 설정)', () => {
  const ADMIN_COOKIES: AuthCookieConfig = {
    accessName: 'cf_admin_at',
    refreshName: null,
    accessMaxAgeSec: 1800,
    secure: false,
  };
  const PATH = '/api/v1/admin/admins/312345678901234567/otp/recovery';
  const BODY = '{"currentPassword":"pw-secret-1","code":"123456"}';
  const codes = Array.from({ length: 8 }, (_, i) => `code${i}-xxxxx`);
  const recover = (headers: Record<string, string> = { 'sec-fetch-site': 'same-origin' }) =>
    request(PATH, {
      method: 'POST',
      body: BODY,
      cookie: 'cf_admin_at=admin-access',
      headers: { 'content-type': 'application/json', ...headers },
    });

  afterEach(() => vi.restoreAllMocks());

  it('재인증 본문을 그대로 넘기고, 새 복구 코드 응답을 no-store 로 중계하되 남기지 않는다', async () => {
    const upstream = envelope(200, true, { recoveryCodes: codes });
    upstream.headers.set('cache-control', 'no-store');
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(upstream);
    const logs = (['log', 'info', 'warn', 'error', 'debug'] as const).map((level) =>
      vi.spyOn(console, level).mockImplementation(() => {}),
    );
    const handler = createProxyHandler({
      gatewayUrl: GATEWAY,
      cookies: ADMIN_COOKIES,
      fetch: fetchImpl,
    });

    const res = await handler(recover());

    expect(res.status).toBe(200);
    const [url, init] = fetchImpl.mock.calls[0]!;
    expect(urlOf(url)).toBe(`${GATEWAY}${PATH}`);
    expect(init?.method).toBe('POST');
    expect(init?.cache).toBe('no-store');
    expect(new TextDecoder().decode(init?.body as ArrayBuffer)).toBe(BODY);
    expect(authOf(init)).toBe('Bearer admin-access');
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect(res.headers.getSetCookie()).toEqual([]);
    expect((await res.json()).dataBody).toEqual({ recoveryCodes: codes });
    for (const spy of logs) expect(spy).not.toHaveBeenCalled();
  });

  it('다른 origin 에서 온 복구 요청은 게이트웨이로 보내지 않는다(BFF_003)', async () => {
    const fetchImpl = vi.fn<typeof fetch>();
    const handler = createProxyHandler({
      gatewayUrl: GATEWAY,
      cookies: ADMIN_COOKIES,
      fetch: fetchImpl,
    });

    const res = await handler(recover({ 'sec-fetch-site': 'cross-site' }));

    expect(res.status).toBe(403);
    expect(fetchImpl).not.toHaveBeenCalled();
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_003' } });
  });

  it.each([
    [400, 'AUTH_032'],
    [400, 'AUTH_035'],
    [400, 'AUTH_045'],
    [404, 'AUTH_033'],
    [404, 'AUTH_036'],
    [409, 'AUTH_044'],
    [503, 'AUTH_013'],
  ])('%i %s 는 재시도 없이 그대로 중계한다', async (status, code) => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(status, false, null, code));
    const handler = createProxyHandler({
      gatewayUrl: GATEWAY,
      cookies: ADMIN_COOKIES,
      fetch: fetchImpl,
    });

    const res = await handler(recover());

    expect(res.status).toBe(status);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: code } });
  });

  it('429 AUTH_043 은 Retry-After 와 함께 중계한다', async () => {
    const upstream = envelope(429, false, null, 'AUTH_043');
    upstream.headers.set('retry-after', '900');
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(upstream);
    const handler = createProxyHandler({
      gatewayUrl: GATEWAY,
      cookies: ADMIN_COOKIES,
      fetch: fetchImpl,
    });

    const res = await handler(recover());

    expect(res.status).toBe(429);
    expect(res.headers.get('retry-after')).toBe('900');
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('401 은 refresh 쿠키가 없는 설정이라 재발급 · 재시도 없이 중계한다(본문을 두 번 보내지 않는다)', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(unauthorized());
    const handler = createProxyHandler({
      gatewayUrl: GATEWAY,
      cookies: ADMIN_COOKIES,
      fetch: fetchImpl,
    });

    const res = await handler(recover());

    expect(res.status).toBe(401);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });
});

describe('createProxyHandler — 비회원 상담(#223)', () => {
  const GUEST_HEADER = 'x-support-guest-token';
  const PATH = '/api/v1/support/conversations';
  const guestOf = (init?: RequestInit) => new Headers(init?.headers).get(GUEST_HEADER);
  const withGuest = (fetchImpl: typeof fetch) => {
    const anonymousHeaders = vi.fn(() => ({ [GUEST_HEADER]: 'guest-from-cookie' }));
    const handler = createProxyHandler({
      gatewayUrl: GATEWAY,
      cookies: COOKIES,
      fetch: fetchImpl,
      anonymousHeaders,
    });
    return { handler, anonymousHeaders };
  };

  it.each([
    '/api/v1/support/guest-sessions',
    '/api/v1/support/guest-sessions/',
    '/api/v1/support/guest-sessions//',
    '/api/v1/SUPPORT/Guest-Sessions',
    '/api/v1/support/guest%2Dsessions',
    '/api/v1/support%2Fguest-sessions',
    '/api/v1/support//guest-sessions',
    '/api/v1/support/guest-sessions;x=1',
    '/api/v1/support;x/guest-sessions;y/',
    '/api/v1/support/./guest-sessions',
    '/api/v1/support/faqs/../guest-sessions',
    '/api/v1/support/faqs/..%2Fguest-sessions',
    '/api/v1/support/x%2F.%2F..%2Fguest-sessions',
    '/api/v1/support%5Cguest-sessions',
    '/api/v1/support/guest-sessions;a%5Cx',
    '/api/v1/support/guest-sessions;a%2Fx',
    '/api/v1/support/guest-sessions?x=1',
  ])('발급 경로는 일반 프록시가 중계하지 않는다 — %s', async (path) => {
    const fetchImpl = vi.fn<typeof fetch>();
    const admin: AuthCookieConfig = { ...COOKIES, refreshName: null, refreshMaxAgeSec: undefined };
    for (const cookies of [COOKIES, admin]) {
      const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies, fetch: fetchImpl });
      const res = await handler(request(path, { method: 'POST' }));
      expect(res.status).toBe(404);
      expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_001' } });
    }
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('브라우저가 보낸 비회원 헤더는 버린다 — 옵션이 없거나 undefined 를 줘도 같다', async () => {
    for (const anonymousHeaders of [undefined, () => undefined]) {
      const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true));
      const handler = createProxyHandler({
        gatewayUrl: GATEWAY,
        cookies: COOKIES,
        fetch: fetchImpl,
        anonymousHeaders,
      });
      await handler(request(PATH, { headers: { [GUEST_HEADER]: 'from-browser' } }));
      expect(guestOf(fetchImpl.mock.calls[0]![1])).toBeNull();
    }
  });

  it('인증 쿠키가 둘 다 없으면 헤더를 더하고 브라우저 값을 덮는다. 나머지 헤더 규칙은 같다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200, true));
    const { handler } = withGuest(fetchImpl);
    await handler(
      request(PATH, {
        method: 'POST',
        body: '{}',
        cookie: 'cf_gs=guest',
        headers: {
          [GUEST_HEADER]: 'from-browser',
          authorization: 'Bearer from-browser',
          'idempotency-key': 'key-1',
          'x-real-ip': '203.0.113.7',
          'x-forwarded-for': '198.51.100.1',
        },
      }),
    );
    const headers = new Headers(fetchImpl.mock.calls[0]![1]?.headers);
    expect(headers.get(GUEST_HEADER)).toBe('guest-from-cookie');
    expect(headers.get('authorization')).toBeNull();
    expect(headers.get('cookie')).toBeNull();
    expect(headers.get('idempotency-key')).toBe('key-1');
    expect(headers.get('x-forwarded-for')).toBe('203.0.113.7');
  });

  it('access 만 있으면 401 이어도, 토큰 없이 다시 보낼 때도 붙이지 않는다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async () => unauthorized());
    const { handler, anonymousHeaders } = withGuest(fetchImpl);
    await handler(request(PATH, { cookie: 'cf_at=access; cf_gs=guest' }));
    expect(fetchImpl).toHaveBeenCalledTimes(2);
    for (const [, init] of fetchImpl.mock.calls) expect(guestOf(init)).toBeNull();
    expect(anonymousHeaders).not.toHaveBeenCalled();
  });

  it('refresh 만 있으면 재발급 뒤 요청에도 붙이지 않는다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async (input) =>
      urlOf(input).endsWith(REISSUE_PATH)
        ? envelope(200, true, { accessToken: 'guest-a2', refreshToken: 'guest-r2' })
        : envelope(200, true),
    );
    const { handler, anonymousHeaders } = withGuest(fetchImpl);
    await handler(request(PATH, { cookie: 'cf_rt=guest-refresh-only; cf_gs=guest' }));
    expect(fetchImpl).toHaveBeenCalledTimes(2);
    for (const [, init] of fetchImpl.mock.calls) expect(guestOf(init)).toBeNull();
    expect(anonymousHeaders).not.toHaveBeenCalled();
  });

  it('재발급이 거절돼 토큰 없이 보내는 요청에도 붙이지 않는다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async (input) =>
      urlOf(input).endsWith(REISSUE_PATH) ? envelope(401, false, null, 'AUTH_012') : unauthorized(),
    );
    const { handler, anonymousHeaders } = withGuest(fetchImpl);
    const res = await handler(request(PATH, { cookie: 'cf_rt=guest-refresh-dead; cf_gs=guest' }));
    const sent = fetchImpl.mock.calls.filter(([input]) => urlOf(input).endsWith(PATH));
    expect(sent).toHaveLength(1);
    expect(authOf(sent[0]![1])).toBeNull();
    expect(guestOf(sent[0]![1])).toBeNull();
    expect(anonymousHeaders).not.toHaveBeenCalled();
    expect(res.headers.getSetCookie()).toHaveLength(2);
  });
});
