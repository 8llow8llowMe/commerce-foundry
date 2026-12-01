import { ApiError } from '@cf/api-client';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { loadProductHeaderEdit, reloadProductHeaderEdit } from './load-header-edit';
import { adminProduct } from './test-fixtures';

const serverFetch = vi.hoisted(() => vi.fn());
vi.mock('@/lib/server-api', () => ({ serverFetch }));

beforeEach(() => {
  serverFetch.mockReset();
});

describe('loadProductHeaderEdit', () => {
  it('기존 상품 조회를 사용하고 편집기에 표시할 설명만 정제한다', async () => {
    const descriptionHtml =
      '<h2>소재</h2><p onclick="bad()"><strong>면</strong></p><script>bad()</script>' +
      '<table><tr><td colspan="2">기존 표</td></tr></table>' +
      '<img src="https://example.test/photo.png" alt="소재 사진">';
    const product = adminProduct({ descriptionHtml });
    serverFetch.mockResolvedValue(product);

    const result = await loadProductHeaderEdit(product.productId);
    expect(serverFetch).toHaveBeenCalledOnce();
    expect(serverFetch).toHaveBeenCalledWith(`/api/v1/admin/products/${product.productId}`);
    expect(result.kind).toBe('ok');
    if (result.kind !== 'ok') throw new Error('상품 조회 실패');
    expect(result.product.descriptionHtml).toBe(descriptionHtml);
    expect(result.initialDescriptionHtml).toContain('<h2>소재</h2><p><strong>면</strong></p>');
    expect(result.initialDescriptionHtml).toContain('<td colspan="2">기존 표</td>');
    expect(result.initialDescriptionHtml).toContain('alt="소재 사진"');
    expect(result.initialDescriptionHtml).not.toMatch(/onclick|script|bad\(/);
  });

  it('올바르지 않은 상품 경로는 조회하지 않는다', async () => {
    await expect(loadProductHeaderEdit('../products')).resolves.toEqual({ kind: 'notFound' });
    expect(serverFetch).not.toHaveBeenCalled();
  });
});

describe('reloadProductHeaderEdit', () => {
  it.each([
    ['PRODUCT_001', 'gone'],
    ['COMMON_001', 'failed'],
    [null, 'failed'],
  ] as const)('404 재조회에서는 상품이 없을 때만 편집을 끝낸다 (%s)', async (code, kind) => {
    serverFetch.mockRejectedValue(new ApiError('notFound', 404, code, '재조회 실패'));
    await expect(reloadProductHeaderEdit('42')).resolves.toEqual({ kind });
  });

  it('최신 설명도 같은 정책으로 정제해 표시한다', async () => {
    const product = adminProduct({ descriptionHtml: '<p onclick="bad()">새 설명</p>' });
    serverFetch.mockResolvedValue(product);
    await expect(reloadProductHeaderEdit(product.productId)).resolves.toEqual({
      kind: 'ok',
      product,
      initialDescriptionHtml: '<p>새 설명</p>',
    });
  });
});
