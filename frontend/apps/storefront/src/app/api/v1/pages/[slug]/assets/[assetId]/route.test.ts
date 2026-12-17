import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const upstream = vi.fn<typeof fetch>();
const FLAG = 'STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED';
const ORIGIN = 'http://localhost:3000';
const ASSET_ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const IMAGE_PATH = `/api/v1/pages/sample-page/assets/${ASSET_ID}`;
const WEBP = new Uint8Array([0x52, 0x49, 0x46, 0x46, 4, 0, 0, 0, 0x57, 0x45, 0x42, 0x50]);

const image = () =>
  new Response(WEBP, {
    headers: {
      'content-type': 'image/webp',
      'cache-control': 'public, max-age=300',
      'x-content-type-options': 'nosniff',
    },
  });

describe('게시 페이지 이미지 익명 BFF', () => {
  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset();
    vi.stubGlobal('fetch', upstream);
    vi.stubEnv(FLAG, 'true');
    vi.stubEnv('GATEWAY_URL', 'http://gateway.test:8000');
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  it('고객 쿠키가 있어도 토큰 없이 정확한 경로만 보내고 공개 캐시와 바이트를 그대로 넘긴다', async () => {
    upstream.mockResolvedValueOnce(image());
    const { GET } = await import('./route');

    const response = await GET(
      new Request(`${ORIGIN}${IMAGE_PATH}?ignored=1`, {
        headers: { cookie: 'cf_at=synthetic-access; cf_rt=synthetic-refresh', accept: 'image/*' },
      }),
    );

    expect(upstream).toHaveBeenCalledOnce();
    const [target, init] = upstream.mock.calls[0]!;
    expect(target).toBe(`http://gateway.test:8000${IMAGE_PATH}`);
    expect(new Headers(init?.headers).get('authorization')).toBeNull();
    expect(new Headers(init?.headers).get('cookie')).toBeNull();
    expect(response.status).toBe(200);
    expect(response.headers.get('cache-control')).toBe('public, max-age=300');
    expect(response.headers.get('set-cookie')).toBeNull();
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(WEBP);
  });

  it.each([undefined, '', 'false', 'TRUE', '1'])(
    '공개 렌더러 플래그가 %s 이면 게이트웨이를 부르지 않고 404',
    async (flag) => {
      vi.stubEnv(FLAG, flag);
      const { GET } = await import('./route');
      const response = await GET(new Request(`${ORIGIN}${IMAGE_PATH}`));
      expect(upstream).not.toHaveBeenCalled();
      expect(response.status).toBe(404);
      expect(response.headers.get('cache-control')).toBe('no-store');
    },
  );

  it.each([
    IMAGE_PATH.toUpperCase(),
    `/api/v1/pages/sample-page/assets/${ASSET_ID.toUpperCase()}`,
    `/api/v1/pages/Sample-Page/assets/${ASSET_ID}`,
    `/api/v1/pages/sample%2Dpage/assets/${ASSET_ID}`,
    `/api/v1/pages/sample-page/assets/%30${ASSET_ID.slice(1)}`,
    `/api/v1/pages/sample-page/assets/${ASSET_ID}%2F..%2F..`,
    `/api/v1/pages/${'a'.repeat(81)}/assets/${ASSET_ID}`,
    `/api/v1/pages/two--parts/assets/${ASSET_ID}`,
  ])('변형 경로 %s 는 게이트웨이를 부르지 않고 404', async (path) => {
    const { GET } = await import('./route');
    const response = await GET(new Request(`${ORIGIN}${path}`));
    expect(upstream).not.toHaveBeenCalled();
    expect(response.status).toBe(404);
    expect(await response.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_001' } });
  });

  it('GET 만 내보낸다(HEAD 는 핸들러가 405)', async () => {
    const route = await import('./route');
    expect(Object.keys(route).sort()).toEqual(['GET', 'dynamic']);
    const response = await route.GET(new Request(`${ORIGIN}${IMAGE_PATH}`, { method: 'HEAD' }));
    expect(response.status).toBe(405);
    expect(upstream).not.toHaveBeenCalled();
  });
});
