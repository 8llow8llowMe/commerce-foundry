import { ApiError } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import type { ProductListItem } from '@/lib/catalog/types';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { withLocalePrefix } from '@/lib/i18n/routing';
import SearchPage, { generateMetadata } from './page';

const { getI18n, serverFetch } = vi.hoisted(() => ({
  getI18n: vi.fn(),
  serverFetch: vi.fn(),
}));
vi.mock('@/lib/i18n/server', () => ({ getI18n }));
vi.mock('@/lib/server-api', () => ({ serverFetch }));

const item: ProductListItem = {
  productId: '42',
  name: 'Linen shirt',
  thumbnail: null,
  hoverImage: null,
  salePrice: { amount: 1000, currency: 'KRW' },
  listPrice: null,
  discountRate: null,
  hasOptionSurcharge: false,
  saleStatus: { code: 'ON_SALE', name: '판매중', description: '' },
  customOrder: false,
  preorder: false,
};

function setLocale(locale: Locale) {
  const dict = getDictionary(locale);
  const prefix = locale === 'en' ? '/en' : '';
  getI18n.mockResolvedValue({ dict, href: (path: string) => withLocalePrefix(prefix, path) });
  return { locale, prefix, dict };
}

async function renderPage(keyword?: string | string[], locale: Locale = 'ko') {
  const context = setLocale(locale);
  const page = await SearchPage({
    params: Promise.resolve({ locale }),
    searchParams: Promise.resolve({ keyword }),
  });
  return renderToStaticMarkup(<LocaleProvider {...context}>{page}</LocaleProvider>);
}

beforeEach(() => {
  getI18n.mockReset();
  serverFetch.mockReset().mockResolvedValue({ contents: [], hasNext: false });
});

describe('스토어프론트 상품 검색', () => {
  it.each([
    { locale: 'ko', title: '상품 검색', field: '상품명', action: '/search' },
    { locale: 'en', title: 'Product search', field: 'Product name', action: '/en/search' },
  ] as const)(
    '$locale에서 상품명 입력 폼을 같은 언어로 제출한다',
    async ({ locale, title, field, action }) => {
      const html = await renderPage(undefined, locale);
      expect(html).toContain(`>${title}</h1>`);
      expect(html).toContain(`action="${action}"`);
      expect(html).toContain('method="get"');
      expect(html).toContain('role="search"');
      expect(html).toContain(`>${field}</label>`);
      expect(html).toContain('name="keyword"');
      expect(html).toMatch(/maxlength="100"/i);
      expect(serverFetch).not.toHaveBeenCalled();
    },
  );

  it('빈 값과 공백은 상품 조회 없이 입력 화면을 그린다', async () => {
    const html = await renderPage('  	 ');
    expect(html).not.toContain('검색 결과가 없습니다.');
    expect(serverFetch).not.toHaveBeenCalled();
  });

  it('첫 검색어를 정리해 공개 상품 목록의 첫 페이지에서 조회하고 상품 카드를 그린다', async () => {
    const keyword = '린넨 & Silk+_%';
    serverFetch.mockResolvedValue({ contents: [item], hasNext: true });
    const html = await renderPage([`  ${keyword} `, '무시할 값'], 'en');

    expect(serverFetch).toHaveBeenCalledOnce();
    const [path, init, options] = serverFetch.mock.calls[0] ?? [];
    expect(path).toMatch(/^\/api\/v1\/products\?/);
    const params = new URL(path, 'https://example.test').searchParams;
    expect(Object.fromEntries(params)).toEqual({
      keyword,
      sortType: 'NEWEST',
      page: '0',
      size: '24',
    });
    expect(init).toBeUndefined();
    expect(options).toEqual({ anonymous: true });
    expect(html).toContain('aria-label="Search results"');
    expect(html).toContain('value="린넨 &amp; Silk+_%"');
    expect(html).toContain('href="/en/products/42"');
    expect(html).toContain('Linen shirt');
    expect(html).toContain(getDictionary('en').shop.more);
  });

  it.each([
    { locale: 'ko', message: '검색 결과가 없습니다.' },
    { locale: 'en', message: 'No products match your search.' },
  ] as const)('$locale에서 결과 없음 안내를 표시한다', async ({ locale, message }) => {
    const html = await renderPage('일치하지 않는 이름', locale);
    expect(html).toContain(message);
    expect(html).not.toContain('href="/products/');
  });

  it('검색어 원문이 100자를 넘으면 API를 호출하지 않고 필드 오류를 표시한다', async () => {
    const html = await renderPage(` ${'가'.repeat(100)}`);
    expect(html).toContain('aria-invalid="true"');
    expect(html).toContain('aria-describedby="product-search-keyword-error"');
    expect(html).toContain('검색어는 100자 이하로 입력해 주세요.');
    expect(serverFetch).not.toHaveBeenCalled();
  });

  it('검색어 원문 100자는 조회한다', async () => {
    await renderPage('가'.repeat(100));
    expect(serverFetch).toHaveBeenCalledOnce();
  });

  it.each([
    { locale: 'ko', prefix: '', message: '검색 결과를 불러오지 못했습니다.' },
    { locale: 'en', prefix: '/en', message: 'Unable to load search results.' },
  ] as const)(
    '$locale 조회 실패 시 현지화한 안내와 검색어를 보존한 재시도 링크를 표시한다',
    async ({ locale, prefix, message }) => {
      serverFetch.mockRejectedValue(new ApiError('server', 500, 'PRODUCT_500', '서버 오류 원문'));
      const html = await renderPage('Silk & Linen', locale);
      expect(html).toContain(message);
      expect(html).toContain(`href="${prefix}/search?keyword=Silk+%26+Linen"`);
      expect(html).not.toContain('서버 오류 원문');
      expect(html).not.toContain(getDictionary(locale).search.empty);
    },
  );

  it('검색 페이지 제목을 번역하고 임의 검색어 URL은 색인하지 않는다', async () => {
    setLocale('en');
    expect(await generateMetadata()).toEqual({
      title: 'Product search',
      robots: { index: false },
    });
  });
});
