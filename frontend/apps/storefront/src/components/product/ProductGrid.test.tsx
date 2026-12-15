// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import type { ProductListItem } from '@/lib/catalog/types';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { ProductGrid } from './ProductGrid';

const item = (productId: string): ProductListItem => ({
  productId,
  name: `상품 ${productId}`,
  thumbnail: null,
  hoverImage: null,
  salePrice: { amount: 1000, currency: 'KRW' },
  listPrice: null,
  discountRate: null,
  hasOptionSurcharge: false,
  saleStatus: { code: 'ON_SALE', name: '판매중', description: '' },
  customOrder: false,
  preorder: false,
});

const QUERY = { categoryId: null, sort: 'NEWEST' } as const;

describe('ProductGrid (서버 렌더 초기 상태)', () => {
  it('첫 페이지 상품을 그리고, 다음이 있으면 더 보기 버튼을 둔다', () => {
    const html = renderToStaticMarkup(
      <ProductGrid query={QUERY} initial={{ contents: [item('1'), item('2')], hasNext: true }} />,
    );
    expect(html.match(/href="\/products\//g)).toHaveLength(2);
    expect(html).toContain('더 보기');
    expect(html).toContain('role="status"');
  });

  it('마지막 페이지면 더 보기 버튼이 없다', () => {
    const html = renderToStaticMarkup(
      <ProductGrid query={QUERY} initial={{ contents: [item('1')], hasNext: false }} />,
    );
    expect(html).not.toContain('더 보기');
  });

  it('상품이 없으면 빈 안내를 보여 준다', () => {
    const html = renderToStaticMarkup(
      <ProductGrid query={QUERY} initial={{ contents: [], hasNext: false }} />,
    );
    expect(html).toContain('아직 등록된 상품이 없습니다.');
    expect(html).not.toContain('<ul');
  });
});

it('IntersectionObserver 없이 더 보기를 눌러도 검색어와 언어가 다음 요청에 유지된다', async () => {
  const keyword = '린넨 & Silk+_%';
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(
      Response.json(
        {
          dataHeader: {
            success: false,
            resultCode: 'PRODUCT_500',
            resultMessage: '서버 오류 원문',
          },
          dataBody: null,
        },
        { status: 500 },
      ),
    )
    .mockResolvedValueOnce(
      Response.json({
        dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
        dataBody: { contents: [item('2')], hasNext: false },
      }),
    );
  vi.stubGlobal('fetch', fetchImpl);
  vi.stubGlobal('IntersectionObserver', undefined);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const container = document.createElement('div');
  const root = createRoot(container);

  try {
    await act(async () =>
      root.render(
        <LocaleProvider locale="en" prefix="/en" dict={en}>
          <ProductGrid
            query={{ ...QUERY, keyword }}
            initial={{ contents: [item('1')], hasNext: true }}
          />
        </LocaleProvider>,
      ),
    );

    const button = container.querySelector('button');
    expect(button?.textContent).toBe(en.shop.more);
    await act(async () => button?.click());

    expect(container.querySelector('[role="status"]')?.textContent).toBe(en.shop.loadMoreFailed);
    const retry = container.querySelector('button');
    expect(retry?.textContent).toBe(en.shop.retry);
    await act(async () => retry?.click());

    expect(fetchImpl).toHaveBeenCalledTimes(2);
    for (const [path, init] of fetchImpl.mock.calls) {
      expect(typeof path).toBe('string');
      const request = new URL(String(path), 'https://example.test');
      expect(request.pathname).toBe('/api/v1/products');
      expect(Object.fromEntries(request.searchParams)).toEqual({
        keyword,
        sortType: 'NEWEST',
        page: '1',
        size: '24',
      });
      expect(new Headers(init?.headers).get('accept-language')).toBe('en');
    }
    expect(container.querySelector('a[href="/en/products/1"]')).not.toBeNull();
    expect(container.querySelector('a[href="/en/products/2"]')).not.toBeNull();
    expect(container.querySelector('button')).toBeNull();
  } finally {
    await act(async () => root.unmount());
    vi.unstubAllGlobals();
  }
});

it.each([
  { locale: 'en' as const, dict: en, prefix: '/en', expected: en.shop.loadMoreFailed },
  { locale: 'ko' as const, dict: ko, prefix: '', expected: '서버 국문 문구' },
])(
  '더 보기 실패는 국문에서 서버 문구, 영문에서 범용 영문 문구다 ($locale)',
  async ({ locale, dict, prefix, expected }) => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>().mockResolvedValue(
        Response.json(
          {
            dataHeader: {
              success: false,
              resultCode: 'PRODUCT_500',
              resultMessage: '서버 국문 문구',
            },
            dataBody: null,
          },
          { status: 500 },
        ),
      ),
    );
    vi.stubGlobal('IntersectionObserver', undefined);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    const container = document.createElement('div');
    const root = createRoot(container);

    try {
      await act(async () =>
        root.render(
          <LocaleProvider locale={locale} prefix={prefix} dict={dict}>
            <ProductGrid query={QUERY} initial={{ contents: [item('1')], hasNext: true }} />
          </LocaleProvider>,
        ),
      );
      await act(async () => container.querySelector('button')?.click());

      expect(container.querySelector('[role="status"]')?.textContent).toBe(expected);
    } finally {
      await act(async () => root.unmount());
      vi.unstubAllGlobals();
    }
  },
);
