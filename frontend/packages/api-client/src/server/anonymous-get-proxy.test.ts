import { describe, expect, it, vi } from 'vitest';
import { createAnonymousGetProxyHandler } from './anonymous-get-proxy';

const GATEWAY = 'http://gateway.test:8000';
const ORIGIN = 'http://localhost:3000';
const ASSET_ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const IMAGE_PATH = `/api/v1/pages/sample-page/assets/${ASSET_ID}`;
// 합성 바이트 — 앞 8바이트만 PNG 시그니처다
const PNG = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 255, 7]);
const EXACT_PATH =
  /^\/api\/v1\/pages\/[a-z0-9]+(?:-[a-z0-9]+)*\/assets\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

const resolvePath = vi.fn((request: Request) => {
  const { pathname } = new URL(request.url);
  return EXACT_PATH.test(pathname) ? pathname : null;
});

const handlerWith = (fetchImpl: typeof fetch, clientIpHeader: string | null = null) =>
  createAnonymousGetProxyHandler({
    gatewayUrl: GATEWAY,
    fetch: fetchImpl,
    clientIpHeader,
    resolvePath,
    allowedContentTypes: ['image/jpeg', 'image/png', 'image/webp'],
  });

const image = (contentType = 'image/png') =>
  new Response(PNG, {
    status: 200,
    headers: {
      'content-type': contentType,
      'content-length': String(PNG.length),
      'cache-control': 'public, max-age=300',
      'x-content-type-options': 'nosniff',
      'content-security-policy': 'sandbox',
      'set-cookie': 'upstream=discard',
    },
  });

const envelope = (status: number, resultCode: string, headers: Record<string, string> = {}) =>
  Response.json(
    { dataHeader: { success: false, resultCode, resultMessage: 'synthetic' }, dataBody: null },
    { status, headers: { 'cache-control': 'no-store', ...headers } },
  );

const request = (path = IMAGE_PATH, init: RequestInit = {}) =>
  new Request(`${ORIGIN}${path}`, init);

describe('createAnonymousGetProxyHandler', () => {
  it('쿠키가 있어도 토큰 · 재발급 · Set-Cookie 없이 Accept 만 넘기고 공개 캐시 헤더와 바이트를 보존한다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(image());
    const incoming = request(IMAGE_PATH, {
      headers: {
        cookie: 'cf_at=synthetic-access; cf_rt=synthetic-refresh',
        authorization: 'Bearer supplied',
        accept: 'image/avif,image/webp,*/*',
        'accept-language': 'en',
        'x-forwarded-for': '198.51.100.9',
        'x-real-ip': '203.0.113.7',
      },
    });

    const res = await handlerWith(fetchImpl, 'x-real-ip')(incoming);

    expect(fetchImpl).toHaveBeenCalledOnce();
    const [url, init] = fetchImpl.mock.calls[0]!;
    expect(url).toBe(`${GATEWAY}${IMAGE_PATH}`);
    expect(init).toMatchObject({
      method: 'GET',
      redirect: 'manual',
      cache: 'no-store',
      signal: incoming.signal,
    });
    const sent = new Headers(init!.headers);
    expect([...sent.keys()].sort()).toEqual(['accept', 'x-forwarded-for']);
    expect(sent.get('accept')).toBe('image/avif,image/webp,*/*');
    expect(sent.get('x-forwarded-for')).toBe('203.0.113.7');

    expect(res.status).toBe(200);
    expect(res.headers.get('cache-control')).toBe('public, max-age=300');
    expect(res.headers.get('content-type')).toBe('image/png');
    expect(res.headers.get('x-content-type-options')).toBe('nosniff');
    expect(res.headers.get('content-security-policy')).toBe('sandbox');
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(new Uint8Array(await res.arrayBuffer())).toEqual(PNG);
  });

  it.each(['image/jpeg', 'image/webp', 'IMAGE/PNG; charset=binary'])(
    '허용 형식 %s 는 중계한다',
    async (contentType) => {
      const res = await handlerWith(vi.fn<typeof fetch>().mockResolvedValue(image(contentType)))(
        request(),
      );
      expect(res.status).toBe(200);
    },
  );

  it.each([
    `/api/v1/pages/sample-page/assets/${ASSET_ID.toUpperCase()}`,
    `/api/v1/pages/sample-page/assets/${ASSET_ID.replace('-', '%2D')}`,
    `/api/v1/pages/sample%2Dpage/assets/${ASSET_ID}`,
    `/api/v1/pages/sample-page/assets/..%2F..%2Fadmin`,
    `/api/v1/pages/sample-page/assets/${ASSET_ID}/..`,
    `/api/v1/pages/sample-page/assets/${ASSET_ID}/`,
    `/api/v1/admin/pages/1/assets/${ASSET_ID}`,
  ])('허락하지 않은 경로 %s 는 게이트웨이를 부르지 않고 404 no-store', async (path) => {
    const fetchImpl = vi.fn<typeof fetch>();
    const res = await handlerWith(fetchImpl)(request(path));
    expect(fetchImpl).not.toHaveBeenCalled();
    expect(res.status).toBe(404);
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_001' } });
  });

  it.each(['HEAD', 'POST', 'DELETE'])('%s 는 게이트웨이를 부르지 않고 405', async (method) => {
    const fetchImpl = vi.fn<typeof fetch>();
    const res = await handlerWith(fetchImpl)(request(IMAGE_PATH, { method }));
    expect(fetchImpl).not.toHaveBeenCalled();
    expect(res.status).toBe(405);
    expect(res.headers.get('allow')).toBe('GET');
    expect(res.headers.get('cache-control')).toBe('no-store');
  });

  it.each([
    [404, 'PAGE_DOCUMENT_003', null],
    [503, 'PAGE_DOCUMENT_030', '1'],
    [503, 'PAGE_DOCUMENT_030', null],
    [400, 'PAGE_DOCUMENT_101', null],
  ] as const)(
    '%i %s 봉투와 Retry-After(%s)를 그대로 중계한다',
    async (status, code, retryAfter) => {
      const extra: Record<string, string> = retryAfter ? { 'retry-after': retryAfter } : {};
      const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(status, code, extra));
      const res = await handlerWith(fetchImpl)(request());
      expect(fetchImpl).toHaveBeenCalledOnce();
      expect(res.status).toBe(status);
      expect(res.headers.get('cache-control')).toBe('no-store');
      expect(res.headers.get('retry-after')).toBe(retryAfter);
      expect(res.headers.get('x-content-type-options')).toBe('nosniff');
      expect(await res.json()).toMatchObject({ dataHeader: { resultCode: code } });
    },
  );

  it('캐시를 허락한 오류 응답도 no-store 로 덮는다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValue(envelope(502, 'GATEWAY_002', { 'cache-control': 'public, max-age=60' }));
    const res = await handlerWith(fetchImpl)(request());
    expect(res.status).toBe(502);
    expect(res.headers.get('cache-control')).toBe('no-store');
  });

  it('연결 실패는 BFF_002 503 no-store', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockRejectedValue(new TypeError('fetch failed'));
    const res = await handlerWith(fetchImpl)(request());
    expect(res.status).toBe(503);
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_002' } });
  });

  it('브라우저가 끊으면 게이트웨이 요청도 끊긴다', async () => {
    const controller = new AbortController();
    const fetchImpl = vi.fn<typeof fetch>(
      (_input, init) =>
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () => reject(init.signal!.reason));
        }),
    );
    const pending = handlerWith(fetchImpl)(request(IMAGE_PATH, { signal: controller.signal }));
    controller.abort();
    const res = await pending;
    expect(fetchImpl.mock.calls[0]![1]!.signal!.aborted).toBe(true);
    expect(res.status).toBe(503);
  });

  it.each([
    ['text/html', 200],
    ['application/json', 200],
    ['image/svg+xml', 200],
    ['', 200],
    ['image/png', 302],
  ])('2xx · 3xx 의 %s (%i) 는 중계하지 않고 502 no-store', async (contentType, status) => {
    const upstream = new Response(status === 302 ? null : '<svg/>', {
      status,
      headers: contentType
        ? { 'content-type': contentType, location: 'https://storage.example.test/x' }
        : {},
    });
    const res = await handlerWith(vi.fn<typeof fetch>().mockResolvedValue(upstream))(request());
    expect(res.status).toBe(502);
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect(res.headers.get('location')).toBeNull();
    expect(await res.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_007' } });
  });
});
