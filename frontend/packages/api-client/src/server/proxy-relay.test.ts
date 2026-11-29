import { describe, expect, it, vi } from 'vitest';
import type { AuthCookieConfig } from './cookies';
import { createProxyHandler, relay } from './proxy';
import { REISSUE_PATH } from './reissue';

// 공개 캐시 응답(브랜드 이미지 `public, max-age=300`, #601)과 BFF 가 심는 쿠키가 겹칠 때의 캐시 헤더

const GATEWAY = 'http://gateway.test:8000';
const COOKIES: AuthCookieConfig = {
  accessName: 'cf_at',
  refreshName: 'cf_rt',
  accessMaxAgeSec: 1800,
  refreshMaxAgeSec: 1209600,
  secure: false,
};
const PNG = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3]);
const IMAGE_PATH = '/api/v1/store/brand-assets/images/3/LOGO/a1b2c3d4-0000-4000-8000-000000000001';

const image = () =>
  new Response(PNG, {
    status: 200,
    headers: {
      'content-type': 'image/png',
      'cache-control': 'max-age=300, public',
      'content-length': String(PNG.length),
    },
  });

describe('relay — 캐시 헤더', () => {
  it('심는 쿠키가 없으면 서비스의 Cache-Control · Content-Type · 바이트를 그대로 넘긴다', async () => {
    const res = relay(image(), []);
    expect(res.headers.get('cache-control')).toBe('max-age=300, public');
    expect(res.headers.get('content-type')).toBe('image/png');
    expect(res.headers.has('content-length')).toBe(false);
    expect(new Uint8Array(await res.arrayBuffer())).toEqual(PNG);
  });

  it('쿠키를 심으면 공개 캐시를 private, no-store 로 덮는다', () => {
    const res = relay(image(), ['cf_at=x; Path=/; HttpOnly']);
    expect(res.headers.get('cache-control')).toBe('private, no-store');
    expect(res.headers.getSetCookie()).toEqual(['cf_at=x; Path=/; HttpOnly']);
  });

  it('access 만료로 먼저 재발급한 공개 이미지 응답도 공유 캐시에 남지 않는다', async () => {
    const fetchImpl = vi.fn<typeof fetch>(async (input) => {
      const url = typeof input === 'string' ? input : input.toString();
      return url.endsWith(REISSUE_PATH)
        ? new Response(
            JSON.stringify({
              dataHeader: {
                success: true,
                resultCode: null,
                resultMessage: null,
                fieldErrors: null,
              },
              dataBody: { accessToken: 'access-2', refreshToken: 'refresh-2' },
            }),
            { status: 200, headers: { 'content-type': 'application/json' } },
          )
        : image();
    });
    const handler = createProxyHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });
    const headers = new Headers({ cookie: 'cf_rt=refresh-1' });
    const res = await handler(new Request(`http://localhost:3000${IMAGE_PATH}`, { headers }));

    expect(res.status).toBe(200);
    expect(res.headers.getSetCookie()).toHaveLength(2);
    expect(res.headers.get('cache-control')).toBe('private, no-store');
    expect(new Uint8Array(await res.arrayBuffer())).toEqual(PNG);
  });
});
