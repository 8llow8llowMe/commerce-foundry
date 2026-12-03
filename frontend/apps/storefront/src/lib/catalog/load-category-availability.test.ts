import { ApiError } from '@cf/api-client';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  CATEGORY_AVAILABILITY_PATH,
  loadUnavailableCategoryIds,
} from './load-category-availability';

const serverFetch = vi.hoisted(() => vi.fn());
vi.mock('@/lib/server-api', () => ({ serverFetch }));

beforeEach(() => {
  serverFetch.mockReset();
});

describe('loadUnavailableCategoryIds', () => {
  it('국내 시장을 토큰 없이 조회하고 명시적으로 비어 있는 ID만 넘긴다', async () => {
    serverFetch.mockResolvedValue([
      { categoryId: '1', hasSellableProducts: false },
      { categoryId: '2', hasSellableProducts: true },
    ]);
    await expect(loadUnavailableCategoryIds('ko')).resolves.toEqual(new Set(['1']));
    expect(serverFetch).toHaveBeenCalledWith(
      CATEGORY_AVAILABILITY_PATH,
      { cache: 'no-store', signal: expect.any(AbortSignal) },
      { anonymous: true },
    );
  });

  it('영문 국제 화면은 국내 시장을 조회하지 않는다', async () => {
    await expect(loadUnavailableCategoryIds('en')).resolves.toEqual(new Set());
    expect(serverFetch).not.toHaveBeenCalled();
  });

  it.each([
    new ApiError('validation', 400, 'PRODUCT_007', null),
    new ApiError('unavailable', 503, null, null),
    new DOMException('timeout', 'TimeoutError'),
  ])('미지원·오류·시간 초과에는 기존 노출을 유지한다 (%s)', async (error) => {
    serverFetch.mockRejectedValue(error);
    await expect(loadUnavailableCategoryIds('ko')).resolves.toEqual(new Set());
  });
});
