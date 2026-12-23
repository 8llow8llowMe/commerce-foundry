import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const GATEWAY = 'http://gateway.test:8000';
const PATH = '/api/v1/support/guest-sessions';
const TOKEN = 'Synthetic_guest-token'.padEnd(43, 'x');
const upstream = vi.fn<typeof fetch>();

const request = (method: string, cookie?: string) =>
  new Request(`http://localhost:3000${PATH}`, {
    method,
    headers: { 'sec-fetch-site': 'same-origin', ...(cookie ? { cookie } : {}) },
  });

describe('비회원 상담 자격 BFF', () => {
  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset();
    vi.stubGlobal('fetch', upstream);
    vi.stubEnv('GATEWAY_URL', GATEWAY);
    vi.stubEnv('STOREFRONT_SUPPORT_WIDGET_ENABLED', 'true');
    vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', 'true');
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  it('POST 는 토큰을 쿠키로만 주고 DELETE 는 같은 Path 로 지운다', async () => {
    upstream.mockResolvedValue(
      Response.json(
        {
          dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
          dataBody: { token: TOKEN, expiresAt: new Date(Date.now() + 3_600_000).toISOString() },
        },
        { status: 201 },
      ),
    );
    const route = await import('./route');
    const issued = await route.POST(request('POST'));
    expect(upstream).toHaveBeenCalledOnce();
    expect(upstream.mock.calls[0]![0]).toBe(`${GATEWAY}${PATH}`);
    expect(issued.status).toBe(200);
    expect(await issued.text()).not.toContain(TOKEN);
    expect(issued.headers.getSetCookie()).toEqual([
      expect.stringMatching(
        new RegExp(
          `^cf_gs=${TOKEN}; Path=/api/v1/support; HttpOnly; SameSite=Strict; Max-Age=3(600|59\\d)$`,
        ),
      ),
    ]);

    const cleared = await route.DELETE(request('DELETE', `cf_gs=${TOKEN}`));
    expect(cleared.status).toBe(200);
    expect(cleared.headers.getSetCookie()).toEqual([
      'cf_gs=; Path=/api/v1/support; HttpOnly; SameSite=Strict; Max-Age=0',
    ]);
    expect(upstream).toHaveBeenCalledOnce();
  });

  it.each([
    ['true', undefined],
    ['true', 'TRUE'],
    ['false', 'true'],
  ])('위젯 %j · 비회원 %j 이면 404 이고 게이트웨이를 부르지 않는다', async (widget, guest) => {
    const route = await import('./route');
    // 요청마다 읽는다 — 모듈을 불러온 뒤에 바꾼 값이 적용된다
    vi.stubEnv('STOREFRONT_SUPPORT_WIDGET_ENABLED', widget);
    vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', guest);
    for (const response of [
      await route.POST(request('POST')),
      await route.DELETE(request('DELETE')),
    ]) {
      expect(response.status).toBe(404);
      expect(await response.json()).toMatchObject({ dataHeader: { resultCode: 'BFF_001' } });
    }
    expect(upstream).not.toHaveBeenCalled();
  });

  it('고객 쿠키 이름으로 회원을 가려 발급하지 않는다', async () => {
    const route = await import('./route');
    expect((await route.POST(request('POST', 'cf_at=a'))).status).toBe(403);
    expect((await route.POST(request('POST', 'cf_rt=r'))).status).toBe(403);
    expect(upstream).not.toHaveBeenCalled();
  });

  it('POST · DELETE 만 내보낸다', async () => {
    expect(Object.keys(await import('./route')).sort()).toEqual(['DELETE', 'POST', 'dynamic']);
  });
});
