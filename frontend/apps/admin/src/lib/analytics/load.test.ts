import { ApiError } from '@cf/api-client';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { loadDailyViews, loadTopProducts, normalizeDailyViews, normalizeTopProducts } from './load';

const { apiFetch } = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));

const PERIOD = { from: '2026-11-01', to: '2026-11-29' };

beforeEach(() => {
  apiFetch.mockReset();
});

describe('loadTopProducts', () => {
  it('기간을 싣고 BFF 를 부르며, 성공이면 줄을 준다', async () => {
    apiFetch.mockResolvedValueOnce([{ productId: '42', views: 7 }]);
    await expect(loadTopProducts(PERIOD)).resolves.toEqual({
      kind: 'ok',
      rows: [{ productId: '42', views: 7 }],
    });
    expect(apiFetch).toHaveBeenCalledWith(
      '/api/v1/admin/analytics/products/top?from=2026-11-01&to=2026-11-29',
      { signal: undefined },
    );
  });

  it('401 · 403 은 상태, 400 기간 오류는 기간 안내, 그 밖은 다시 불러오기다', async () => {
    apiFetch.mockRejectedValueOnce(new ApiError('unauthorized', 401, 'SECURITY_001', null));
    await expect(loadTopProducts(PERIOD)).resolves.toEqual({
      kind: 'denied',
      denied: 'unauthorized',
    });
    apiFetch.mockRejectedValueOnce(new ApiError('forbidden', 403, 'SECURITY_005', null));
    await expect(loadTopProducts(PERIOD)).resolves.toEqual({ kind: 'denied', denied: 'forbidden' });
    apiFetch.mockRejectedValueOnce(
      new ApiError('server', 400, 'VISIT_ANALYTICS_101', '조회 날짜는 ...'),
    );
    await expect(loadTopProducts(PERIOD)).resolves.toEqual({ kind: 'invalidPeriod' });
    for (const error of [
      new ApiError('server', 400, 'COMMON_001', null),
      new ApiError('unavailable', 503, null, null),
      new ApiError('network', 0, null, null),
    ]) {
      apiFetch.mockRejectedValueOnce(error);
      await expect(loadTopProducts(PERIOD)).resolves.toEqual({ kind: 'failed' });
    }
  });

  it('모양이 다른 응답(배열 아님)은 실패다', async () => {
    apiFetch.mockResolvedValueOnce({ contents: [] });
    await expect(loadTopProducts(PERIOD)).resolves.toEqual({ kind: 'failed' });
  });

  it('취소는 그대로 던진다', async () => {
    const controller = new AbortController();
    controller.abort();
    apiFetch.mockRejectedValueOnce(new DOMException('aborted', 'AbortError'));
    await expect(loadTopProducts(PERIOD, controller.signal)).rejects.toThrow('aborted');
  });
});

describe('loadDailyViews', () => {
  it('상품 경로로 부르고, 400 상품 오류는 상품 안내다', async () => {
    apiFetch.mockResolvedValueOnce([{ day: '2026-11-27', views: 4 }]);
    await expect(loadDailyViews('42', PERIOD)).resolves.toEqual({
      kind: 'ok',
      rows: [{ day: '2026-11-27', views: 4 }],
    });
    expect(apiFetch).toHaveBeenCalledWith(
      '/api/v1/admin/analytics/products/42/daily?from=2026-11-01&to=2026-11-29',
      { signal: undefined },
    );
    apiFetch.mockRejectedValueOnce(new ApiError('server', 400, 'VISIT_ANALYTICS_102', null));
    await expect(loadDailyViews('42', PERIOD)).resolves.toEqual({ kind: 'invalidProduct' });
  });
});

describe('normalize', () => {
  it('순위는 모양이 틀린 줄 · 같은 상품의 두 번째 줄을 뺀다', () => {
    expect(
      normalizeTopProducts([
        { productId: '1', views: 3 },
        { productId: 2, views: 3 },
        { productId: '0', views: 3 },
        { productId: '3', views: -1 },
        { productId: '4', views: 1.5 },
        null,
        { productId: '1', views: 2 },
        { productId: '5', views: 0 },
      ]),
    ).toEqual([
      { productId: '1', views: 3 },
      { productId: '5', views: 0 },
    ]);
    expect(normalizeTopProducts(null)).toBeNull();
  });

  it('일별은 달력 날짜 · 0 이상 정수만', () => {
    expect(
      normalizeDailyViews([
        { day: '2026-11-27', views: 4 },
        { day: '2026-11-31', views: 1 },
        { day: '2026-11-28T00:00:00', views: 1 },
        { day: '2026-11-29', views: '2' },
      ]),
    ).toEqual([{ day: '2026-11-27', views: 4 }]);
    expect(normalizeDailyViews('x')).toBeNull();
  });
});
