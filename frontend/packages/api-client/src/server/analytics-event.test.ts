import { describe, expect, it, vi } from 'vitest';
import {
  ANALYTICS_EVENTS_PATH,
  createAnalyticsEventHandler,
  isAcceptedContent,
} from './analytics-event';
import type { AuthCookieConfig } from './cookies';

const GATEWAY = 'http://gateway.test:8000';
const ORIGIN = 'http://localhost:3000';
const COOKIES: AuthCookieConfig = {
  accessName: 'cf_at',
  refreshName: 'cf_rt',
  accessMaxAgeSec: 1800,
  refreshMaxAgeSec: 1209600,
  secure: false,
};
const EVENT = JSON.stringify({
  type: 'PRODUCT_VIEW',
  eventId: '5aa7e291-a1bb-47f4-9d9a-2fbb162268c9',
  productId: '42',
  consent: true,
});
const UA = 'Mozilla/5.0 (test browser)';

const request = (init: { body?: BodyInit | null; headers?: Record<string, string> } = {}) =>
  new Request(`${ORIGIN}${ANALYTICS_EVENTS_PATH}`, {
    method: 'POST',
    body: init.body === undefined ? EVENT : init.body,
    headers: {
      'content-type': 'text/plain;charset=UTF-8',
      'sec-fetch-site': 'same-origin',
      'user-agent': UA,
      ...init.headers,
    },
  });

const handlerWith = (
  fetchImpl: typeof fetch,
  clientIpHeader: string | null = 'x-real-ip',
  enabled = true,
) =>
  createAnalyticsEventHandler({
    gatewayUrl: GATEWAY,
    cookies: COOKIES,
    fetch: fetchImpl,
    clientIpHeader,
    enabled,
  });

const noContent = () =>
  vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 204 }));
const sentHeaders = (fetchImpl: ReturnType<typeof vi.fn<typeof fetch>>, call = 0) =>
  new Headers(fetchImpl.mock.calls[call]![1]!.headers);

describe('createAnalyticsEventHandler', () => {
  it('수집이 꺼져 있으면 아무것도 보지 않고 게이트웨이를 부르지 않은 채 204 다', async () => {
    const fetchImpl = noContent();
    const handler = handlerWith(fetchImpl, 'x-real-ip', false);

    const member = await handler(request({ headers: { cookie: 'cf_at=tok' } }));
    // 다른 출처 · 큰 본문이어도 거절 응답 대신 같은 204 다(꺼진 경로는 아무 판단도 하지 않는다)
    const crossSite = await handler(
      request({ body: 'x'.repeat(2048), headers: { 'sec-fetch-site': 'cross-site' } }),
    );

    expect(member.status).toBe(204);
    expect(member.body).toBeNull();
    expect(crossSite.status).toBe(204);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('정해 둔 경로로 User-Agent · 클라이언트 IP · Bearer 를 싣고 Cookie 는 넘기지 않는다', async () => {
    const fetchImpl = noContent();

    const res = await handlerWith(fetchImpl)(
      request({
        headers: {
          cookie: 'cf_at=tok; cf_rt=ref; other=1',
          authorization: 'Bearer evil',
          'x-forwarded-for': '9.9.9.9',
          'x-real-ip': '203.0.113.7',
        },
      }),
    );

    expect(res.status).toBe(204);
    expect(res.body).toBeNull();
    const [url, init] = fetchImpl.mock.calls[0]!;
    expect(url).toBe(`${GATEWAY}${ANALYTICS_EVENTS_PATH}`);
    expect(init!.method).toBe('POST');
    expect(new TextDecoder().decode(init!.body as ArrayBuffer)).toBe(EVENT);
    const sent = sentHeaders(fetchImpl);
    expect(sent.get('user-agent')).toBe(UA);
    expect(sent.get('content-type')).toBe('text/plain;charset=UTF-8');
    expect(sent.get('authorization')).toBe('Bearer tok');
    expect(sent.get('x-forwarded-for')).toBe('203.0.113.7');
    expect(sent.get('cookie')).toBeNull();
  });

  it('인증 쿠키가 없는 비회원은 Bearer 없이 한 번 보낸다', async () => {
    const fetchImpl = noContent();

    const res = await handlerWith(fetchImpl)(request({ headers: { cookie: 'other=1' } }));

    expect(res.status).toBe(204);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(sentHeaders(fetchImpl).get('authorization')).toBeNull();
  });

  it('refresh 쿠키만 있으면(access 만료) 재발급도 비회원 전송도 하지 않고 204 로 끝낸다', async () => {
    const fetchImpl = noContent();

    const res = await handlerWith(fetchImpl)(request({ headers: { cookie: 'cf_rt=ref' } }));

    expect(res.status).toBe(204);
    expect(res.body).toBeNull();
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('토큰을 붙였는데 401 이면 토큰 없이 다시 보내지 않고 204 로 끝낸다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValue(
        Response.json(
          { dataHeader: { success: false, resultCode: 'SECURITY_002' }, dataBody: null },
          { status: 401, headers: { 'set-cookie': 'x=1' } },
        ),
      );

    const res = await handlerWith(fetchImpl)(
      request({ headers: { cookie: 'cf_at=expired; cf_rt=ref' } }),
    );

    expect(res.status).toBe(204);
    expect(res.body).toBeNull();
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(sentHeaders(fetchImpl).get('authorization')).toBe('Bearer expired');
  });

  it('토큰 없이 받은 401 은 다시 보내지 않고 그대로 중계한다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(new Response('{}', { status: 401 }));

    const res = await handlerWith(fetchImpl)(request());

    expect(res.status).toBe(401);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('다른 출처의 요청은 게이트웨이를 부르지 않고 403 BFF_003 이다', async () => {
    const fetchImpl = noContent();

    const crossSite = await handlerWith(fetchImpl)(
      request({ headers: { 'sec-fetch-site': 'cross-site' } }),
    );
    const otherOrigin = new Request(`${ORIGIN}${ANALYTICS_EVENTS_PATH}`, {
      method: 'POST',
      body: EVENT,
      headers: { 'content-type': 'application/json', origin: 'https://evil.test' },
    });
    const legacy = await handlerWith(fetchImpl)(otherOrigin);

    expect(crossSite.status).toBe(403);
    expect(await crossSite.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_003' } });
    expect(legacy.status).toBe(403);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('1KiB 를 넘는 본문은 게이트웨이로 보내지 않고 413 이다', async () => {
    const fetchImpl = noContent();
    const big = 'x'.repeat(1025);

    const res = await handlerWith(fetchImpl)(request({ body: big }));
    // Content-Length 없이 흘러오는 본문도 읽다가 끊는다
    const streamed = await handlerWith(fetchImpl)(
      new Request(`${ORIGIN}${ANALYTICS_EVENTS_PATH}`, {
        method: 'POST',
        body: new ReadableStream<Uint8Array>({
          start: (controller) => {
            controller.enqueue(new TextEncoder().encode(big.slice(0, 600)));
            controller.enqueue(new TextEncoder().encode(big.slice(600)));
            controller.close();
          },
        }),
        headers: { 'content-type': 'application/json', 'sec-fetch-site': 'same-origin' },
        duplex: 'half',
      } as RequestInit),
    );

    expect(res.status).toBe(413);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_005' } });
    expect(streamed.status).toBe(413);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('Content-Length 가 1KiB 를 넘는다고 하면 본문을 읽기 전에 413 이다', async () => {
    const fetchImpl = noContent();
    const incoming = request({ body: 'x', headers: { 'content-length': '2048' } });
    expect(incoming.headers.get('content-length')).toBe('2048');

    const res = await handlerWith(fetchImpl)(incoming);

    expect(res.status).toBe(413);
    expect(incoming.bodyUsed).toBe(false);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('1KiB 까지는 보낸다', async () => {
    const fetchImpl = noContent();

    const res = await handlerWith(fetchImpl)(request({ body: 'x'.repeat(1024) }));

    expect(res.status).toBe(204);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('상한은 글자 수가 아니라 UTF-8 바이트다', async () => {
    const fetchImpl = noContent();

    // '가' 는 3바이트 — 342자는 1026바이트, 341자는 1023바이트
    const over = await handlerWith(fetchImpl)(request({ body: '가'.repeat(342) }));
    expect(over.status).toBe(413);
    expect(fetchImpl).not.toHaveBeenCalled();

    const under = await handlerWith(fetchImpl)(request({ body: '가'.repeat(341) }));
    expect(under.status).toBe(204);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('본문을 읽다 끊기면 게이트웨이를 부르지 않고 400 BFF_006 이다', async () => {
    const fetchImpl = noContent();
    const broken = new Request(`${ORIGIN}${ANALYTICS_EVENTS_PATH}`, {
      method: 'POST',
      body: new ReadableStream<Uint8Array>({
        start: (controller) => controller.error(new Error('connection reset')),
      }),
      headers: { 'content-type': 'application/json', 'sec-fetch-site': 'same-origin' },
      duplex: 'half',
    } as RequestInit);

    const res = await handlerWith(fetchImpl)(broken);

    expect(res.status).toBe(400);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_006' } });
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('json · text/plain 이 아니거나 압축 본문이면 415 BFF_004 이다', async () => {
    const fetchImpl = noContent();

    const form = await handlerWith(fetchImpl)(
      request({ headers: { 'content-type': 'application/x-www-form-urlencoded' } }),
    );
    const gzip = await handlerWith(fetchImpl)(
      request({ headers: { 'content-type': 'application/json', 'content-encoding': 'gzip' } }),
    );

    expect(form.status).toBe(415);
    expect(await form.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_004' } });
    expect(gzip.status).toBe(415);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('게이트웨이 실패 상태는 봉투 · Retry-After 그대로 중계하고 Set-Cookie 는 버린다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValue(
        Response.json(
          { dataHeader: { success: false, resultCode: 'GATEWAY_003' }, dataBody: null },
          { status: 429, headers: { 'retry-after': '1', 'set-cookie': 'x=1' } },
        ),
      );

    const res = await handlerWith(fetchImpl)(request());

    expect(res.status).toBe(429);
    expect(res.headers.get('retry-after')).toBe('1');
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it('게이트웨이에 연결하지 못하면 503 BFF_002 이다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockRejectedValue(new TypeError('fetch failed'));

    const res = await handlerWith(fetchImpl)(request());

    expect(res.status).toBe(503);
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_002' } });
  });
});

describe('isAcceptedContent', () => {
  it.each([
    ['application/json', true],
    ['application/json; charset=utf-8', true],
    ['text/plain;charset=UTF-8', true],
    ['TEXT/PLAIN', true],
    ['text/html', false],
    ['multipart/form-data; boundary=x', false],
  ])('%s → %s', (type, accepted) => {
    expect(isAcceptedContent(new Headers({ 'content-type': type }))).toBe(accepted);
  });

  it('Content-Type 이 없으면 받지 않는다', () => {
    expect(isAcceptedContent(new Headers())).toBe(false);
  });
});
