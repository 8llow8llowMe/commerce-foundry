import { ApiError } from '@cf/api-client';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  failedNameIds,
  loadProductName,
  loadProductNames,
  productLabel,
  type ProductName,
} from './product-names';

const { apiFetch } = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));

beforeEach(() => {
  apiFetch.mockReset();
});

describe('loadProductName', () => {
  it('어드민 상품 상세의 이름을 읽는다', async () => {
    apiFetch.mockResolvedValueOnce({ productId: '42', name: '여름 저고리' });
    await expect(loadProductName('42')).resolves.toEqual({ kind: 'ok', name: '여름 저고리' });
    expect(apiFetch).toHaveBeenCalledWith('/api/v1/admin/products/42', { signal: undefined });
  });

  it('404 · 400 은 없는 상품, 그 밖 · 이름 없는 응답은 실패다', async () => {
    apiFetch.mockRejectedValueOnce(new ApiError('notFound', 404, 'PRODUCT_001', null));
    await expect(loadProductName('42')).resolves.toEqual({ kind: 'missing' });
    apiFetch.mockRejectedValueOnce(new ApiError('server', 400, 'PRODUCT_105', null));
    await expect(loadProductName('42')).resolves.toEqual({ kind: 'missing' });
    apiFetch.mockRejectedValueOnce(new ApiError('unavailable', 503, null, null));
    await expect(loadProductName('42')).resolves.toEqual({ kind: 'failed' });
    apiFetch.mockRejectedValueOnce(new ApiError('forbidden', 403, 'SECURITY_005', null));
    await expect(loadProductName('42')).resolves.toEqual({ kind: 'failed' });
    apiFetch.mockResolvedValueOnce({ name: '  ' });
    await expect(loadProductName('42')).resolves.toEqual({ kind: 'failed' });
  });
});

describe('loadProductNames', () => {
  it('동시에 limit 개까지만 부르고, 하나 끝날 때마다 알린다', async () => {
    let running = 0;
    let peak = 0;
    const loadOne = vi.fn(async (productId: string): Promise<ProductName> => {
      running += 1;
      peak = Math.max(peak, running);
      await new Promise((resolve) => setTimeout(resolve, 1));
      running -= 1;
      return { kind: 'ok', name: `이름 ${productId}` };
    });
    const loaded: string[] = [];
    const ids = Array.from({ length: 10 }, (_, index) => String(index + 1));
    await loadProductNames(ids, (productId) => loaded.push(productId), { limit: 4, loadOne });
    expect(loadOne).toHaveBeenCalledTimes(10);
    expect(peak).toBe(4);
    expect([...loaded].sort((a, b) => Number(a) - Number(b))).toEqual(ids);
  });

  it('취소되면 남은 요청을 시작하지 않고 던진다', async () => {
    const controller = new AbortController();
    const loadOne = vi.fn(async (): Promise<ProductName> => {
      controller.abort();
      return { kind: 'missing' };
    });
    const onLoaded = vi.fn();
    await expect(
      loadProductNames(['1', '2', '3'], onLoaded, {
        signal: controller.signal,
        limit: 1,
        loadOne,
      }),
    ).rejects.toBeDefined();
    expect(loadOne).toHaveBeenCalledTimes(1);
    expect(onLoaded).not.toHaveBeenCalled();
  });
});

describe('productLabel', () => {
  it('이름을 못 읽은 상품은 "상품 {아이디}" 와 이유를 보인다', () => {
    expect(productLabel('7', { kind: 'ok', name: '치마' })).toEqual({ title: '치마', note: null });
    expect(productLabel('7', { kind: 'missing' })).toEqual({
      title: '상품 7',
      note: '삭제됐거나 찾을 수 없음',
    });
    expect(productLabel('7', { kind: 'failed' })).toEqual({
      title: '상품 7',
      note: '이름을 불러오지 못함',
    });
    // 읽는 중에도 이름 자리는 "상품 {아이디}" 이고 상태는 보조 설명에만 있다
    expect(productLabel('7', undefined)).toEqual({ title: '상품 7', note: '이름 불러오는 중…' });
  });

  it('다시 부를 대상은 실패한 이름뿐이다(없음 · 성공 · 아직 모름은 아니다)', () => {
    const names = new Map<string, ProductName>([
      ['1', { kind: 'ok', name: '치마' }],
      ['2', { kind: 'failed' }],
      ['3', { kind: 'missing' }],
      ['4', { kind: 'failed' }],
    ]);
    expect(failedNameIds(['1', '2', '3', '4', '5'], names)).toEqual(['2', '4']);
  });
});
