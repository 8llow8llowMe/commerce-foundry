import { ApiError } from '@cf/api-client';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { CATEGORY_AVAILABILITY_PATH } from '@/lib/catalog/load-category-availability';
import type { CategoryItem } from '@/lib/catalog/types';
import { getDictionary } from '@/lib/i18n/dictionaries';
import ShopPage from './page';

const { getI18n, serverFetch } = vi.hoisted(() => ({ getI18n: vi.fn(), serverFetch: vi.fn() }));
vi.mock('@/lib/i18n/server', () => ({ getI18n, localeAlternates: vi.fn() }));
vi.mock('@/lib/server-api', () => ({ serverFetch }));
vi.mock('@/components/product/ProductGrid', () => ({ ProductGrid: () => <div>상품 목록</div> }));

const categories: CategoryItem[] = [
  {
    categoryId: '1',
    name: '부모 카테고리',
    displayOrder: 0,
    children: [
      { categoryId: '11', name: '북마크 카테고리', displayOrder: 0, children: [] },
      { categoryId: '12', name: '숨길 형제', displayOrder: 1, children: [] },
    ],
  },
  { categoryId: '2', name: '판정 누락 카테고리', displayOrder: 1, children: [] },
];

function loadShop(searchParams: Record<string, string> = {}) {
  return ShopPage({
    params: Promise.resolve({ locale: 'ko' }),
    searchParams: Promise.resolve(searchParams),
  });
}

beforeEach(() => {
  getI18n.mockReset().mockResolvedValue({
    locale: 'ko',
    dict: getDictionary('ko'),
    href: (path: string) => path,
  });
  serverFetch.mockReset().mockImplementation(async (path: string) => {
    if (path === '/api/v1/categories') return { categories };
    if (path === CATEGORY_AVAILABILITY_PATH) {
      return ['1', '11', '12'].map((categoryId) => ({ categoryId, hasSellableProducts: false }));
    }
    return { contents: [], hasNext: false };
  });
});

describe('SHOP 카테고리 노출', () => {
  it('전체 목록에서는 빈 카테고리 링크를 숨기고 판정 누락 카테고리는 유지한다', async () => {
    const html = renderToStaticMarkup(await loadShop());
    expect(html).not.toContain('부모 카테고리');
    expect(html).toContain('판정 누락 카테고리');
    expect(html).toContain('상품 목록');
  });

  it('부모 판정만 false인 경우 판정이 아직 없는 자손의 진입 링크를 유지한다', async () => {
    serverFetch.mockImplementation(async (path: string) => {
      if (path === '/api/v1/categories') return { categories };
      if (path === CATEGORY_AVAILABILITY_PATH) {
        return [{ categoryId: '1', hasSellableProducts: false }];
      }
      return { contents: [], hasNext: false };
    });

    const html = renderToStaticMarkup(await loadShop());
    expect(html).not.toContain('부모 카테고리');
    expect(html).toContain('href="/shop?category=11"');
  });

  it('빈 카테고리 북마크로 들어오면 제목·선택 계층·정렬과 상품 조회 주소를 유지한다', async () => {
    const html = renderToStaticMarkup(await loadShop({ category: '11', sort: 'PRICE_ASC' }));
    expect(html).toContain('>북마크 카테고리</h1>');
    expect(html).toMatch(/<a [^>]*aria-current="page"[^>]*>부모 카테고리<\/a>/);
    expect(html).toMatch(/<a [^>]*aria-current="page"[^>]*>북마크 카테고리<\/a>/);
    expect(html).not.toContain('숨길 형제');
    expect(html).toContain('href="/shop?category=11&amp;sort=PRICE_DESC"');
    expect(serverFetch).toHaveBeenCalledWith(
      '/api/v1/products?categoryId=11&sortType=PRICE_ASC&page=0&size=24',
      undefined,
      { publicRead: true },
    );
    expect(serverFetch).toHaveBeenCalledWith('/api/v1/categories', undefined, { publicRead: true });
  });
});

describe('SHOP 첫 페이지 실패 문구', () => {
  function failProducts() {
    serverFetch.mockImplementation(async (path: string) => {
      if (path === '/api/v1/categories') return { categories };
      if (path === CATEGORY_AVAILABILITY_PATH) return [];
      throw new ApiError('server', 400, 'PRODUCT_999', '서버 국문 문구');
    });
  }

  it('국문 스토어는 서버 문구를 보인다', async () => {
    failProducts();
    const html = renderToStaticMarkup(await loadShop());
    expect(html).toContain('서버 국문 문구');
  });

  it('영문 스토어는 서버 국문 문구 대신 사전 문구를 보인다', async () => {
    failProducts();
    getI18n.mockResolvedValue({
      locale: 'en',
      dict: getDictionary('en'),
      href: (path: string) => path,
    });
    const html = renderToStaticMarkup(await loadShop());
    expect(html).not.toContain('서버 국문 문구');
    expect(html).toContain(getDictionary('en').shop.loadFailed);
  });
});
