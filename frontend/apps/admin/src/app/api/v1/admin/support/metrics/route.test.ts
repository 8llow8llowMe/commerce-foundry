import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const upstream = vi.fn<typeof fetch>();
const path = '/api/v1/admin/support/metrics';
const origin = 'http://localhost:3001';
const query = '?from=2026-11-01&to=2026-12-02&groupBy=DAY';

describe('상담 일별 지표 전용 BFF', () => {
  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset();
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  it('고정 GET에만 쿠키의 관리자 자격을 중계하고 응답 캐시를 끈다', async () => {
    upstream.mockResolvedValueOnce(
      Response.json(
        { dataHeader: { success: true } },
        {
          headers: { 'Cache-Control': 'public', 'Set-Cookie': 'upstream=discard' },
        },
      ),
    );
    const { GET } = await import('./route');
    const response = await GET(
      new Request(origin + path + query, {
        headers: { Cookie: 'cf_admin_at=synthetic-session', Authorization: 'Bearer supplied' },
      }),
    );
    expect(response.status).toBe(200);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(response.headers.get('Set-Cookie')).toBeNull();
    expect(upstream).toHaveBeenCalledOnce();
    const [target, init] = upstream.mock.calls[0]!;
    expect(new URL(String(target)).pathname + new URL(String(target)).search).toBe(path + query);
    expect(init).toMatchObject({ method: 'GET', cache: 'no-store' });
    expect(new Headers(init?.headers).get('Authorization')).toBe('Bearer synthetic-session');
    expect(new Headers(init?.headers).get('Cookie')).toBeNull();
  });

  it.each([
    ['/api/v1/admin/support/conversations' + query, 'GET', 404, 'BFF_001'],
    [path + query, 'HEAD', 405, null],
    [path + '?from=2026-11-01&to=2026-11-02', 'GET', 400, 'SUPPORT_199'],
    [path + '?from=2026-11-01&to=2026-11-02&groupBy=MONTH', 'GET', 400, 'SUPPORT_198'],
    [path + query + '&to=2026-12-01', 'GET', 400, 'SUPPORT_198'],
    [path + query + '&other=value', 'GET', 400, 'SUPPORT_198'],
    [path + '?from=2026-11-01&to=2026-12-03&groupBy=DAY', 'GET', 400, 'SUPPORT_124'],
  ] as const)('%s %s 는 중계하지 않는다', async (target, method, status, code) => {
    const { GET } = await import('./route');
    const response = await GET(new Request(origin + target, { method }));
    expect(response.status).toBe(status);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    if (code) expect(await response.json()).toMatchObject({ dataHeader: { resultCode: code } });
    expect(upstream).not.toHaveBeenCalled();
  });

  it('OPTIONS는 HEAD를 광고하지 않으며 게이트웨이를 호출하지 않는다', async () => {
    const { OPTIONS } = await import('./route');
    const response = OPTIONS();
    expect(response.status).toBe(204);
    expect(response.headers.get('Allow')).toBe('GET, OPTIONS');
    expect(upstream).not.toHaveBeenCalled();
  });

  it.each([401, 403, 503])('%i 응답은 상태와 봉투를 유지하고 저장하지 않는다', async (status) => {
    const dataHeader = { success: false, resultCode: 'FIXTURE' };
    upstream.mockResolvedValueOnce(Response.json({ dataHeader }, { status }));
    const { GET } = await import('./route');
    const response = await GET(new Request(origin + path + query));
    expect(response.status).toBe(status);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(await response.json()).toMatchObject({ dataHeader });
  });
});
