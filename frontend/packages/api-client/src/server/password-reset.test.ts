import { describe, expect, it, vi } from 'vitest';
import type { AuthCookieConfig } from './cookies';
import { createPasswordResetHandler, PASSWORD_RESET_PATH } from './password-reset';

const GATEWAY = 'http://gateway.test:8000';
const COOKIES: AuthCookieConfig = {
  accessName: 'cf_at',
  refreshName: 'cf_rt',
  accessMaxAgeSec: 1800,
  refreshMaxAgeSec: 1209600,
  secure: false,
};
const BODY = JSON.stringify({ token: 'fake-token', newPassword: 'FixturePassword1880' });
const CLEARED = [
  'cf_at=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
  'cf_rt=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
];

const envelope = (
  status: number,
  code: string | null = null,
  dataBody: unknown = null,
  headers: Record<string, string> = {},
) =>
  new Response(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody,
    }),
    { status, headers: { 'content-type': 'application/json', ...headers } },
  );

const reset = (headers: Record<string, string> = {}) =>
  new Request(`http://localhost:3000${PASSWORD_RESET_PATH}`, {
    method: 'POST',
    headers: {
      'sec-fetch-site': 'same-origin',
      'content-type': 'application/json',
      cookie: 'cf_at=stale-access; cf_rt=refresh-1',
      ...headers,
    },
    body: BODY,
  });

const handlerWith = (fetchImpl: typeof fetch) =>
  createPasswordResetHandler({ gatewayUrl: GATEWAY, cookies: COOKIES, fetch: fetchImpl });

describe('createPasswordResetHandler', () => {
  it('기존 세션을 붙이거나 재발급하지 않고 본문만 넘긴다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(200));
    await handlerWith(fetchImpl)(
      reset({
        authorization: 'Bearer from-browser',
        'x-forwarded-for': '198.51.100.9',
        'x-real-ip': '203.0.113.7',
        'accept-language': 'en',
      }),
    );

    expect(fetchImpl).toHaveBeenCalledTimes(1);
    const [url, init] = fetchImpl.mock.calls[0]!;
    expect(url).toBe(`${GATEWAY}${PASSWORD_RESET_PATH}`);
    expect(init).toMatchObject({ method: 'POST', cache: 'no-store', redirect: 'manual' });
    expect(new TextDecoder().decode(init?.body as ArrayBuffer)).toBe(BODY);
    expect(Object.fromEntries(new Headers(init?.headers))).toEqual({
      accept: 'application/json',
      'accept-language': 'en',
      'content-type': 'application/json',
      'x-forwarded-for': '203.0.113.7',
    });
  });

  it.each([
    [{ socialAccountsUnlinked: true }, true],
    [{ socialAccountsUnlinked: false }, false],
    [{ socialAccountsUnlinked: 'true' }, false],
    [{ socialAccountsUnlinked: true, accessToken: 'fake-access', memberId: '1' }, true],
    [{}, false],
    ['true', false],
    [null, false],
  ])(
    '성공하면 인증 쿠키를 지우고 dataBody(%j)에서 소셜 해제 여부(%s)만 준다',
    async (dataBody, unlinked) => {
      const fetchImpl = vi
        .fn<typeof fetch>()
        .mockResolvedValue(envelope(200, null, dataBody, { 'set-cookie': 'upstream=1' }));
      const res = await handlerWith(fetchImpl)(reset());

      expect(res.status).toBe(200);
      expect(res.headers.get('cache-control')).toBe('no-store');
      expect(res.headers.getSetCookie()).toEqual(CLEARED);
      expect((await res.json()).dataBody).toEqual({ socialAccountsUnlinked: unlinked });
    },
  );

  it.each([
    [400, 'AUTH_066'],
    [401, 'SECURITY_001'],
    [409, 'AUTH_069'],
    [503, 'AUTH_013'],
    [503, 'AUTH_068'],
  ])('실패(%i %s)는 그대로 중계하고 쿠키를 건드리지 않는다', async (status, code) => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(envelope(status, code));
    const res = await handlerWith(fetchImpl)(reset());

    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(res.status).toBe(status);
    expect(res.headers.getSetCookie()).toEqual([]);
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect((await res.json()).dataHeader.resultCode).toBe(code);
  });

  it('429 의 Retry-After 를 넘긴다', async () => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValue(envelope(429, 'AUTH_067', null, { 'retry-after': '42' }));
    const res = await handlerWith(fetchImpl)(reset());
    expect(res.status).toBe(429);
    expect(res.headers.get('retry-after')).toBe('42');
    expect(res.headers.getSetCookie()).toEqual([]);
  });

  it('게이트웨이 연결 실패 · 봉투가 아닌 응답은 BFF_002 503 이고 쿠키를 남긴다', async () => {
    const attempts = [
      vi.fn<typeof fetch>().mockRejectedValue(new TypeError('fetch failed')),
      vi.fn<typeof fetch>().mockResolvedValue(new Response('<html>', { status: 200 })),
    ];
    for (const fetchImpl of attempts) {
      const res = await handlerWith(fetchImpl)(reset());
      expect(res.status).toBe(503);
      expect((await res.json()).dataHeader.resultCode).toBe('BFF_002');
      expect(res.headers.getSetCookie()).toEqual([]);
    }
  });

  it('다른 origin 의 요청은 게이트웨이를 부르지 않고 403 이다', async () => {
    const fetchImpl = vi.fn<typeof fetch>();
    const res = await handlerWith(fetchImpl)(reset({ 'sec-fetch-site': 'cross-site' }));
    expect(res.status).toBe(403);
    expect((await res.json()).dataHeader.resultCode).toBe('BFF_003');
    expect(res.headers.getSetCookie()).toEqual([]);
    expect(fetchImpl).not.toHaveBeenCalled();
  });
});
