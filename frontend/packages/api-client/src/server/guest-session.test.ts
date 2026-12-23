import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AuthCookieConfig } from './cookies';
import {
  clearGuestSessionCookie,
  createGuestSessionHandler,
  GUEST_SESSION_PATH,
  readGuestSessionToken,
} from './guest-session';

const GATEWAY = 'http://gateway.test:8000';
const COOKIES: AuthCookieConfig = {
  accessName: 'cf_at',
  refreshName: 'cf_rt',
  accessMaxAgeSec: 1800,
  refreshMaxAgeSec: 1209600,
  secure: false,
};
const TOKEN = `${'Synthetic_guest-token'.padEnd(42, 'x')}A`;
const OTHER_TOKEN = 'B'.repeat(43);
const NOW = Date.parse('2026-12-01T00:00:00Z');
const WEEK_SEC = 604800;
const CLEARED = 'cf_gs=; Path=/api/v1/support; HttpOnly; SameSite=Strict; Max-Age=0';

const after = (ms: number) => new Date(NOW + ms).toISOString();
const issued = (dataBody: unknown, status = 201, success = true) =>
  Response.json(
    {
      dataHeader: { success, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody,
    },
    { status, headers: { 'set-cookie': 'upstream=1', 'x-upstream': TOKEN } },
  );
const failed = (status: number, resultCode: string, headers?: HeadersInit) =>
  Response.json(
    {
      dataHeader: {
        success: false,
        resultCode,
        resultMessage: '상류 문구',
        fieldErrors: [{ code: 'X', field: 'token', message: TOKEN }],
      },
      dataBody: { token: TOKEN },
      debug: TOKEN,
    },
    { status, headers },
  );

const request = (method: string, headers: Record<string, string> = {}, body?: string) =>
  new Request(`http://localhost:3000${GUEST_SESSION_PATH}`, {
    method,
    body,
    headers: { 'sec-fetch-site': 'same-origin', ...headers },
  });

const setup = (options: { enabled?: boolean; secure?: boolean; clientIpHeader?: null } = {}) => {
  const fetchImpl = vi.fn<typeof fetch>();
  const handler = createGuestSessionHandler({
    gatewayUrl: GATEWAY,
    cookies: { ...COOKIES, secure: options.secure ?? false },
    enabled: () => options.enabled ?? true,
    fetch: fetchImpl,
    clientIpHeader: options.clientIpHeader,
  });
  return { fetchImpl, handler };
};

/** 브라우저 JS 가 볼 수 있는 곳(본문 · Set-Cookie 아닌 헤더)에 토큰이 없는지 보고 본문을 돌려준다 */
const readSafely = async (response: Response) => {
  const text = await response.text();
  expect(text).not.toContain(TOKEN);
  for (const [name, value] of response.headers) {
    if (name !== 'set-cookie') expect(value).not.toContain(TOKEN);
  }
  expect(response.headers.get('cache-control')).toBe('private, no-store');
  return JSON.parse(text);
};

const expectUnavailable = async (response: Response) => {
  expect(response.status).toBe(503);
  expect(response.headers.getSetCookie()).toEqual([]);
  expect(await readSafely(response)).toMatchObject({
    dataHeader: { success: false, resultCode: 'BFF_002' },
    dataBody: null,
  });
};

describe('createGuestSessionHandler', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'], now: NOW });
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  describe('POST — 게이트웨이를 부르기 전에 끝나는 요청', () => {
    it.each(['POST', 'DELETE'])('꺼져 있으면 %s 는 404 BFF_001 이다', async (method) => {
      const { fetchImpl, handler } = setup({ enabled: false });
      const response = await handler(
        request(method, { cookie: `cf_gs=${TOKEN}`, 'sec-fetch-site': 'cross-site' }),
      );
      expect(response.status).toBe(404);
      expect(await readSafely(response)).toMatchObject({ dataHeader: { resultCode: 'BFF_001' } });
      expect(response.headers.getSetCookie()).toEqual([]);
      expect(fetchImpl).not.toHaveBeenCalled();
    });

    it.each([
      ['POST', { 'sec-fetch-site': 'cross-site' }],
      ['POST', { 'sec-fetch-site': 'same-site' }],
      ['DELETE', { 'sec-fetch-site': 'cross-site' }],
    ])('같은 origin 이 아닌 %s %j 는 403 BFF_003 이다', async (method, headers) => {
      const { fetchImpl, handler } = setup();
      const response = await handler(request(method, { ...headers, cookie: `cf_gs=${TOKEN}` }));
      expect(response.status).toBe(403);
      expect(await readSafely(response)).toMatchObject({ dataHeader: { resultCode: 'BFF_003' } });
      expect(response.headers.getSetCookie()).toEqual([]);
      expect(fetchImpl).not.toHaveBeenCalled();
    });

    it.each([
      'cf_at=a',
      'cf_rt=r',
      'cf_at=a; cf_rt=r',
      `cf_rt=r; cf_gs=${TOKEN}`,
      `cf_gs=${TOKEN}; cf_at=a`,
    ])('인증 쿠키가 있으면(%s) 발급하지 않고 403 BFF_003 이다', async (cookie) => {
      const { fetchImpl, handler } = setup();
      const response = await handler(request('POST', { cookie }));
      expect(response.status).toBe(403);
      expect(await readSafely(response)).toMatchObject({ dataHeader: { resultCode: 'BFF_003' } });
      expect(response.headers.getSetCookie()).toEqual([]);
      expect(fetchImpl).not.toHaveBeenCalled();
    });

    it('형식이 맞는 cf_gs 가 있으면 다시 발급하지 않고 200 이다', async () => {
      const { fetchImpl, handler } = setup();
      const response = await handler(request('POST', { cookie: `theme=dark; cf_gs=${TOKEN}` }));
      expect(response.status).toBe(200);
      expect(await readSafely(response)).toEqual({
        dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
        dataBody: null,
      });
      expect(response.headers.getSetCookie()).toEqual([]);
      expect(fetchImpl).not.toHaveBeenCalled();
    });
  });

  describe('POST — 발급', () => {
    it('본문 · 인증 · 비회원 헤더 없이 부르고, 토큰은 쿠키로만 준다', async () => {
      const logs = (['log', 'info', 'warn', 'error', 'debug'] as const).map((level) =>
        vi.spyOn(console, level).mockImplementation(() => undefined),
      );
      const { fetchImpl, handler } = setup();
      fetchImpl.mockResolvedValue(issued({ token: TOKEN, expiresAt: after(WEEK_SEC * 1000) }));
      const response = await handler(
        request(
          'POST',
          {
            cookie: 'theme=dark',
            authorization: 'Bearer from-browser',
            'x-support-guest-token': OTHER_TOKEN,
            'x-real-ip': '203.0.113.7',
            'x-forwarded-for': '198.51.100.1',
          },
          '{"token":"from-browser"}',
        ),
      );

      expect(fetchImpl).toHaveBeenCalledTimes(1);
      const [url, init] = fetchImpl.mock.calls[0]!;
      expect(url).toBe(`${GATEWAY}${GUEST_SESSION_PATH}`);
      expect(init).toMatchObject({ method: 'POST', redirect: 'manual', cache: 'no-store' });
      expect(init?.body).toBeUndefined();
      expect(Object.fromEntries(new Headers(init?.headers))).toEqual({
        accept: 'application/json',
        'x-forwarded-for': '203.0.113.7',
      });

      expect(response.status).toBe(200);
      expect(response.headers.getSetCookie()).toEqual([
        `cf_gs=${TOKEN}; Path=/api/v1/support; HttpOnly; SameSite=Strict; Max-Age=${WEEK_SEC}`,
      ]);
      expect(await readSafely(response)).toEqual({
        dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
        dataBody: null,
      });
      for (const log of logs) expect(log).not.toHaveBeenCalled();
    });

    it('클라이언트 IP 를 모르면 X-Forwarded-For 를 보내지 않는다', async () => {
      const { fetchImpl, handler } = setup({ clientIpHeader: null });
      fetchImpl.mockResolvedValue(issued({ token: TOKEN, expiresAt: after(60_000) }));
      await handler(request('POST', { 'x-real-ip': '203.0.113.7', 'x-forwarded-for': '1.1.1.1' }));
      expect(new Headers(fetchImpl.mock.calls[0]![1]?.headers).has('x-forwarded-for')).toBe(false);
    });

    it('운영 설정이면 Secure 를 붙인다', async () => {
      const { fetchImpl, handler } = setup({ secure: true });
      fetchImpl.mockResolvedValue(issued({ token: TOKEN, expiresAt: after(60_000) }));
      const response = await handler(request('POST'));
      expect(response.headers.getSetCookie()).toEqual([
        `cf_gs=${TOKEN}; Path=/api/v1/support; HttpOnly; SameSite=Strict; Max-Age=60; Secure`,
      ]);
    });

    it.each(['short', `${TOKEN}A`, `${TOKEN.slice(1)}.`, '', '%E0%A4%A'])(
      '형식이 틀린 cf_gs(%j)는 없는 것으로 보고 새로 발급한다',
      async (value) => {
        const { fetchImpl, handler } = setup();
        fetchImpl.mockResolvedValue(issued({ token: TOKEN, expiresAt: after(60_000) }));
        const response = await handler(request('POST', { cookie: `cf_gs=${value}` }));
        expect(fetchImpl).toHaveBeenCalledTimes(1);
        expect(response.headers.getSetCookie()[0]).toContain(`cf_gs=${TOKEN};`);
      },
    );

    it.each([
      ['7일보다 길면 7일로 자른다', after(WEEK_SEC * 1000 + 60_000), WEEK_SEC],
      ['초 아래는 버린다', after(90_999), 90],
      ['1초 남으면 1', after(1000), 1],
      ['마이크로초 표기', '2026-12-01T00:01:00.123456Z', 60],
    ])('Max-Age — %s', async (_, expiresAt, maxAge) => {
      const { fetchImpl, handler } = setup();
      fetchImpl.mockResolvedValue(issued({ token: TOKEN, expiresAt }));
      const response = await handler(request('POST'));
      expect(response.status).toBe(200);
      expect(response.headers.getSetCookie()[0]).toContain(`Max-Age=${maxAge}`);
    });

    it.each([
      ['만료가 과거', { token: TOKEN, expiresAt: after(-1) }],
      ['만료가 지금', { token: TOKEN, expiresAt: after(0) }],
      ['남은 시간이 1초 미만', { token: TOKEN, expiresAt: after(999) }],
      ['만료를 읽을 수 없음', { token: TOKEN, expiresAt: 'soon' }],
      ['만료가 문자열이 아님', { token: TOKEN, expiresAt: NOW + 60_000 }],
      ['만료 없음', { token: TOKEN }],
      ['토큰이 짧음', { token: TOKEN.slice(1), expiresAt: after(60_000) }],
      ['토큰이 김', { token: `${TOKEN}A`, expiresAt: after(60_000) }],
      ['토큰에 base64url 밖 문자', { token: `${TOKEN.slice(1)}+`, expiresAt: after(60_000) }],
      ['토큰 뒤 줄바꿈', { token: `${TOKEN}\n`, expiresAt: after(60_000) }],
      ['토큰 없음', { expiresAt: after(60_000) }],
      ['dataBody null', null],
    ])('201 이어도 계약과 다르면 쿠키 없이 503 BFF_002 — %s', async (_, dataBody) => {
      const { fetchImpl, handler } = setup();
      fetchImpl.mockResolvedValue(issued(dataBody));
      await expectUnavailable(await handler(request('POST')));
    });

    it.each([
      ['200', () => issued({ token: TOKEN, expiresAt: after(60_000) }, 200)],
      ['202', () => issued({ token: TOKEN, expiresAt: after(60_000) }, 202)],
      ['201 success=false', () => issued({ token: TOKEN, expiresAt: after(60_000) }, 201, false)],
      ['204 본문 없음', () => new Response(null, { status: 204 })],
      ['302', () => new Response(null, { status: 302, headers: { location: '/x' } })],
      ['201 JSON 아님', () => new Response(TOKEN, { status: 201 })],
      ['201 봉투 아님', () => Response.json({ token: TOKEN }, { status: 201 })],
      ['502 HTML', () => new Response(`<html>${TOKEN}</html>`, { status: 502 })],
    ])('계약과 다른 응답은 503 BFF_002 다 — %s', async (_, upstream) => {
      const { fetchImpl, handler } = setup();
      fetchImpl.mockResolvedValue(upstream());
      await expectUnavailable(await handler(request('POST')));
    });

    it('연결 실패는 503 BFF_002 다', async () => {
      const { fetchImpl, handler } = setup();
      fetchImpl.mockRejectedValue(new TypeError(`fetch failed ${TOKEN}`));
      await expectUnavailable(await handler(request('POST')));
    });

    it.each([
      [401, 'SECURITY_001'],
      [403, 'SECURITY_003'],
      [409, 'GUEST_SESSION_003'],
      [503, 'GATEWAY_002'],
    ])('상류 %i %s 는 상태 · 코드 · 문구만 옮긴다', async (status, code) => {
      const { fetchImpl, handler } = setup();
      fetchImpl.mockResolvedValue(failed(status, code, { 'x-upstream': TOKEN }));
      const response = await handler(request('POST'));
      expect(response.status).toBe(status);
      expect(response.headers.getSetCookie()).toEqual([]);
      expect(response.headers.get('retry-after')).toBeNull();
      expect(await readSafely(response)).toEqual({
        dataHeader: {
          success: false,
          resultCode: code,
          resultMessage: '상류 문구',
          fieldErrors: null,
        },
        dataBody: null,
      });
    });

    it('429 는 Retry-After 도 옮긴다', async () => {
      const { fetchImpl, handler } = setup();
      fetchImpl.mockResolvedValue(failed(429, 'GATEWAY_006', { 'retry-after': '10' }));
      const response = await handler(request('POST'));
      expect(response.status).toBe(429);
      expect(response.headers.get('retry-after')).toBe('10');
      expect(await readSafely(response)).toMatchObject({
        dataHeader: { resultCode: 'GATEWAY_006' },
      });
    });
  });

  describe('DELETE', () => {
    it.each([null, `cf_gs=${TOKEN}`, `cf_at=a; cf_rt=r; cf_gs=${TOKEN}`])(
      '게이트웨이를 부르지 않고 cf_gs 만 지운다 (쿠키 %s)',
      async (cookie) => {
        const { fetchImpl, handler } = setup();
        const response = await handler(request('DELETE', cookie ? { cookie } : {}));
        expect(response.status).toBe(200);
        expect(response.headers.getSetCookie()).toEqual([CLEARED]);
        expect(await readSafely(response)).toMatchObject({
          dataHeader: { success: true },
          dataBody: null,
        });
        expect(fetchImpl).not.toHaveBeenCalled();
      },
    );
  });
});

describe('비회원 쿠키', () => {
  it('지우기는 심기와 같은 Path · SameSite 를 쓴다', () => {
    expect(clearGuestSessionCookie(false)).toBe(CLEARED);
    expect(clearGuestSessionCookie(true)).toBe(`${CLEARED}; Secure`);
  });

  it('형식이 맞는 값만 읽는다', () => {
    expect(readGuestSessionToken(`cf_gs=${TOKEN}`)).toBe(TOKEN);
    expect(readGuestSessionToken(`cf_gs=${TOKEN}A`)).toBeNull();
    expect(readGuestSessionToken('cf_at=a')).toBeNull();
    expect(readGuestSessionToken(null)).toBeNull();
  });
});
