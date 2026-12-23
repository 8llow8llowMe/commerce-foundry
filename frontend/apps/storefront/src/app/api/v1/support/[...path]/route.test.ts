import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const ORIGIN = 'http://localhost:3000';
const CONVERSATIONS = '/api/v1/support/conversations';
const REISSUE = '/api/v1/auth/token/reissue';
const TOKEN = 'Synthetic_guest-token'.padEnd(43, 'x');
const CLEARED = 'cf_gs=; Path=/api/v1/support; HttpOnly; SameSite=Strict; Max-Age=0';

const upstream = vi.fn<typeof fetch>();

const envelope = (
  status: number,
  resultCode: string | null = null,
  dataBody: unknown = null,
  headers: HeadersInit = {},
) =>
  Response.json(
    {
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    },
    { status, headers },
  );

type Method = 'DELETE' | 'GET' | 'PATCH' | 'POST' | 'PUT';
type Sent = {
  path?: string;
  method?: Method;
  cookie?: string;
  headers?: Record<string, string>;
  body?: string;
};

const requestOf = ({ path = CONVERSATIONS, method = 'GET', cookie, headers, body }: Sent) =>
  new Request(`${ORIGIN}${path}`, {
    method,
    body,
    headers: {
      ...(method === 'GET' ? {} : { 'sec-fetch-site': 'same-origin' }),
      ...(cookie ? { cookie } : {}),
      ...headers,
    },
  });

const urlOf = (input: RequestInfo | URL) => (typeof input === 'string' ? input : input.toString());
const headersOf = (index = 0) => new Headers(upstream.mock.calls[index]![1]?.headers);

const loadSupport = () => import('./route');
const loadGeneric = () => import('@/app/api/[...path]/route');

/** 게이트웨이로 나간 요청과 브라우저가 받는 응답을 모두 비교할 수 있는 값으로 */
async function trace(
  load: () => Promise<Record<Method, (request: Request) => Promise<Response>>>,
  sent: Sent,
  respond: () => typeof fetch,
) {
  vi.resetModules();
  upstream.mockReset();
  upstream.mockImplementation(respond());
  const route = await load();
  const response = await route[sent.method ?? 'GET'](requestOf(sent));
  return {
    calls: upstream.mock.calls.map(([url, init]) => ({
      ...init,
      url: urlOf(url),
      headers: Object.fromEntries(new Headers(init?.headers)),
      body: init?.body instanceof ArrayBuffer ? new TextDecoder().decode(init.body) : init?.body,
    })),
    status: response.status,
    headers: [...response.headers],
    body: await response.text(),
  };
}

beforeEach(() => {
  vi.resetModules();
  upstream.mockReset();
  vi.stubGlobal('fetch', upstream);
  vi.stubEnv('GATEWAY_URL', 'http://gateway.test:8000');
  vi.stubEnv('STOREFRONT_SUPPORT_WIDGET_ENABLED', 'true');
  vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', 'true');
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe('상담 프록시는 일반 프록시와 같다 — 비회원 쿠키가 없을 때', () => {
  const always = (response: () => Response) => () => async () => response();
  /** 재발급 결과와, 새 토큰(new-access)일 때만 성공하는 게이트웨이 */
  const reissuing = (reissue: () => Response) => (): typeof fetch => async (input, init) => {
    if (urlOf(input).endsWith(REISSUE)) return reissue();
    return new Headers(init?.headers).get('authorization') === 'Bearer new-access'
      ? envelope(200, null, { id: '1' })
      : envelope(401, 'SECURITY_001');
  };
  const rotated = () =>
    envelope(200, null, { accessToken: 'new-access', refreshToken: 'new-refresh' });
  const message: Sent = {
    path: `${CONVERSATIONS}/1/messages`,
    method: 'POST',
    body: '{"content":"문의"}',
    headers: {
      'content-type': 'application/json',
      'accept-language': 'en',
      'idempotency-key': 'key-1',
      'x-real-ip': '203.0.113.7',
      'x-forwarded-for': '198.51.100.1',
      'x-support-guest-token': 'from-browser',
      authorization: 'Bearer from-browser',
    },
  };

  const cases: [string, Sent, () => typeof fetch][] = [
    [
      '회원 조회(쿼리 포함)',
      { path: `${CONVERSATIONS}/1/messages?cursor=0&size=20`, cookie: 'cf_at=a' },
      always(() => envelope(200, null, { messages: [] }, { 'set-cookie': 'x=1' })),
    ],
    [
      '회원 쓰기 — 멱등 키',
      { ...message, cookie: 'cf_at=a; cf_rt=r' },
      always(() => envelope(200, null, { id: '2' }, { 'cache-control': 'no-store' })),
    ],
    [
      '401 → 재발급 → 재시도 · 쿠키 회전',
      { ...message, cookie: 'cf_at=old; cf_rt=r1' },
      reissuing(rotated),
    ],
    ['access 만료(refresh 만)', { ...message, cookie: 'cf_rt=r2' }, reissuing(rotated)],
    ['재발급 거절', { ...message, cookie: 'cf_rt=r3' }, reissuing(() => envelope(401, 'AUTH_012'))],
    [
      '재발급 일시 장애',
      { ...message, cookie: 'cf_at=old; cf_rt=r4' },
      reissuing(() => envelope(503, 'AUTH_013')),
    ],
    [
      '회원 429',
      { ...message, cookie: 'cf_at=a' },
      always(() => envelope(429, 'GATEWAY_006', null, { 'retry-after': '3' })),
    ],
    [
      '연결 실패',
      { cookie: 'cf_at=a' },
      () => async () => {
        throw new TypeError('fetch failed');
      },
    ],
    [
      '다른 origin 쓰기',
      { ...message, cookie: 'cf_at=a', headers: { 'sec-fetch-site': 'cross-site' } },
      always(() => envelope(200)),
    ],
    [
      '쿠키 없는 공개 조회',
      { path: '/api/v1/support/faqs?locale=KO' },
      always(() => envelope(200, null, [], { 'cache-control': 'public, max-age=60' })),
    ],
    ['쿠키 없는 상담 — 401 본문 중계', message, always(() => envelope(401, 'GUEST_SESSION_001'))],
    ['PUT', { method: 'PUT', body: '{}', cookie: 'cf_at=a' }, always(() => envelope(405))],
    ['PATCH', { method: 'PATCH', body: '{}', cookie: 'cf_at=a' }, always(() => envelope(405))],
    ['DELETE', { method: 'DELETE', cookie: 'cf_at=a' }, always(() => envelope(405))],
    [
      '발급 경로 변형은 막는다',
      { path: '/api/v1/support/Guest-Sessions/', method: 'POST' },
      always(() => envelope(201, null, { token: TOKEN })),
    ],
  ];

  describe.each(['true', 'false'])('비회원 플래그 %s', (flag) => {
    it.each(cases)('%s', async (_, sent, respond) => {
      vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', flag);
      const generic = await trace(loadGeneric, sent, respond);
      expect(await trace(loadSupport, sent, respond)).toEqual(generic);
    });
  });

  it('회원 재발급 요청은 새 쿠키 두 개를 그대로 심고 cf_gs 를 건드리지 않는다', async () => {
    const result = await trace(
      loadSupport,
      { ...message, cookie: 'cf_at=old; cf_rt=r5' },
      reissuing(rotated),
    );
    const cookies = result.headers.filter(([name]) => name === 'set-cookie');
    expect(result.calls).toHaveLength(3);
    expect(cookies.map(([, value]) => value.split(';')[0])).toEqual([
      'cf_at=new-access',
      'cf_rt=new-refresh',
    ]);
  });

  it('내보내는 메서드가 일반 프록시와 같다', async () => {
    const support = await loadSupport();
    const generic = await loadGeneric();
    expect(Object.keys(support).sort()).toEqual(Object.keys(generic).sort());
    expect(support.dynamic).toBe(generic.dynamic);
  });
});

describe('비회원 상담', () => {
  const guest = `cf_gs=${TOKEN}`;

  it('cf_gs 를 X-Support-Guest-Token 으로 바꾸고 응답은 그대로 중계한다', async () => {
    upstream.mockResolvedValue(envelope(200, null, { id: '1' }, { 'cache-control': 'no-store' }));
    const { POST } = await loadSupport();
    const response = await POST(
      requestOf({
        method: 'POST',
        body: '{"locale":"KO"}',
        cookie: guest,
        headers: { 'x-support-guest-token': 'from-browser' },
      }),
    );
    expect(headersOf().get('x-support-guest-token')).toBe(TOKEN);
    expect(headersOf().get('authorization')).toBeNull();
    expect(headersOf().get('cookie')).toBeNull();
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(response.headers.get('cache-control')).toBe('no-store');
    expect(await response.json()).toMatchObject({ dataBody: { id: '1' } });
  });

  it.each([
    ['비회원 플래그 꺼짐', 'true', 'false', guest],
    ['위젯 플래그 꺼짐', 'false', 'true', guest],
    ['형식 불일치', 'true', 'true', `${guest}A`],
    ['빈 값', 'true', 'true', 'cf_gs='],
  ])('%s 이면 헤더를 싣지 않고, 401 이어도 지우지 않는다', async (_, widget, enabled, cookie) => {
    vi.stubEnv('STOREFRONT_SUPPORT_WIDGET_ENABLED', widget);
    vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', enabled);
    upstream.mockResolvedValue(envelope(401, 'GUEST_SESSION_001'));
    const { GET } = await loadSupport();
    const response = await GET(requestOf({ cookie }));
    expect(headersOf().has('x-support-guest-token')).toBe(false);
    expect(response.status).toBe(401);
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it('보낸 자격이 401 GUEST_SESSION_001 이면 cf_gs 를 지우고 본문은 그대로 중계한다', async () => {
    const rejected = envelope(401, 'GUEST_SESSION_001', null, { 'www-authenticate': 'Guest' });
    const body = await rejected.clone().text();
    upstream.mockResolvedValue(rejected);
    const { GET } = await loadSupport();
    const response = await GET(requestOf({ cookie: guest }));
    expect(response.status).toBe(401);
    expect(response.headers.getSetCookie()).toEqual([CLEARED]);
    expect(response.headers.get('cache-control')).toBe('private, no-store');
    expect(response.headers.get('www-authenticate')).toBe('Guest');
    expect(await response.text()).toBe(body);
  });

  it.each([
    ['다른 401', () => envelope(401, 'SECURITY_001')],
    ['봉투가 아닌 401', () => new Response('GUEST_SESSION_001', { status: 401 })],
    ['본문 없는 401', () => new Response(null, { status: 401 })],
    ['경합 409', () => envelope(409, 'GUEST_SESSION_004')],
    ['404', () => envelope(404, 'SUPPORT_010')],
    ['429', () => envelope(429, 'GATEWAY_006', null, { 'retry-after': '3' })],
    ['503', () => envelope(503, 'GATEWAY_002')],
    ['401 이 아닌데 같은 코드', () => envelope(403, 'GUEST_SESSION_001')],
  ])('%s 는 자격을 지우지 않고 그대로 중계한다', async (_, respond) => {
    const expected = respond();
    upstream.mockResolvedValue(respond());
    const { GET } = await loadSupport();
    const response = await GET(requestOf({ cookie: guest }));
    expect(response.status).toBe(expected.status);
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(response.headers.get('retry-after')).toBe(expected.headers.get('retry-after'));
    expect(await response.text()).toBe(await expected.text());
  });

  it('게이트웨이 연결 실패는 BFF_002 503 이고 자격을 지우지 않는다', async () => {
    upstream.mockRejectedValue(new TypeError('fetch failed'));
    const { GET } = await loadSupport();
    const response = await GET(requestOf({ cookie: guest }));
    expect(response.status).toBe(503);
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it('401 본문이 읽다 끊겨도 응답을 막지 않고 지우지 않는다', async () => {
    const broken = new ReadableStream({
      start: (controller) => controller.error(new Error('cut')),
    });
    upstream.mockResolvedValue(new Response(broken, { status: 401 }));
    const { GET } = await loadSupport();
    const response = await GET(requestOf({ cookie: guest }));
    expect(response.status).toBe(401);
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it.each(['true', 'false'])(
    '인증 쿠키와 함께 온 cf_gs 는 보내지 않고 지운다 (비회원 플래그 %s)',
    async (flag) => {
      vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', flag);
      upstream.mockResolvedValue(envelope(200, null, { id: '1' }));
      const { GET } = await loadSupport();
      const response = await GET(requestOf({ cookie: `cf_at=member; ${guest}` }));
      expect(headersOf().get('authorization')).toBe('Bearer member');
      expect(headersOf().has('x-support-guest-token')).toBe(false);
      expect(response.headers.getSetCookie()).toEqual([CLEARED]);
      expect(response.headers.get('cache-control')).toBe('private, no-store');
      expect(await response.json()).toMatchObject({ dataBody: { id: '1' } });
    },
  );

  it('재발급이 거절된 회원 요청은 비회원으로 바뀌지 않고, 인증 쿠키 삭제에 cf_gs 삭제가 더해진다', async () => {
    upstream.mockImplementation(async (input) =>
      urlOf(input).endsWith(REISSUE)
        ? envelope(401, 'AUTH_012')
        : envelope(401, 'GUEST_SESSION_001'),
    );
    const { GET } = await loadSupport();
    const response = await GET(requestOf({ cookie: `cf_rt=dead; ${guest}` }));
    expect(upstream).toHaveBeenCalledTimes(2);
    expect(headersOf(0).has('x-support-guest-token')).toBe(false);
    expect(headersOf(1).has('x-support-guest-token')).toBe(false);
    expect(response.headers.getSetCookie()).toEqual([
      'cf_at=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
      'cf_rt=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
      CLEARED,
    ]);
  });
});
