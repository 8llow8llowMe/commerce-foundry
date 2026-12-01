// @vitest-environment jsdom

import { ApiError, type Money } from '@cf/api-client';
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { LOCAL_CART_KEY, type LocalCartLine } from '@/lib/cart/local-cart';
import type { ProductDetail } from '@/lib/catalog/types';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { GuestCart } from './GuestCart';

const apiFetch = vi.hoisted(() => vi.fn());
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('@/components/i18n/Link', () => ({
  Link: ({ href, children }: { href: string; children: ReactNode }) => (
    <a href={href}>{children}</a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const status = { code: 'ON_SALE', name: '판매 중', description: '' } as const;
const first: LocalCartLine = {
  skuId: '101',
  productId: '1',
  quantity: 2,
  customOptions: [],
  addedAt: 1,
};
const second = { ...first, skuId: '102', productId: '2' };

function product(line: LocalCartLine, salePrice: Money): ProductDetail {
  return {
    productId: line.productId,
    name: '테스트 상품',
    summary: null,
    categoryPath: [],
    thumbnail: null,
    images: [],
    descriptionHtml: null,
    salePrice: { ...salePrice, amount: 1 }, // 선택한 SKU 단가와 다른 대표가
    listPrice: null,
    discountRate: null,
    saleStatus: status,
    maxQuantityPerOrder: null,
    optionGroups: [],
    skus: [
      {
        skuId: line.skuId,
        optionValueIds: [],
        additionalPrice: { ...salePrice, amount: 0 },
        salePrice,
        saleStatus: status,
      },
    ],
    customOrder: null,
    preorder: null,
  };
}

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
  apiFetch.mockReset();
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  window.localStorage.removeItem(LOCAL_CART_KEY);
});

async function render(lines: LocalCartLine[], locale: 'ko' | 'en' = 'ko') {
  window.localStorage.setItem(LOCAL_CART_KEY, JSON.stringify(lines));
  await act(async () => {
    root.render(
      <LocaleProvider
        locale={locale}
        prefix={locale === 'en' ? '/en' : ''}
        dict={locale === 'en' ? en : ko}
      >
        <GuestCart freeShipping={null} />
      </LocaleProvider>,
    );
  });
}

describe('GuestCart', () => {
  it('상세가 확인될 때까지 합계를 숨기고, 없는 상품은 제외한 뒤 수량 변경을 반영한다', async () => {
    let rejectDetail!: (error: Error) => void;
    const pending = new Promise<never>((_, reject) => {
      rejectDetail = reject;
    });
    apiFetch
      .mockResolvedValueOnce(product(first, { amount: 1200, currency: 'KRW' }))
      .mockReturnValueOnce(pending);

    await render([first, second]);
    expect(container.textContent).toContain(ko.cart.loading);
    expect(container.textContent).not.toContain(ko.cart.guestSubtotal);

    await act(async () => rejectDetail(new ApiError('notFound', 404, 'PRODUCT_001', null)));
    expect(container.textContent).toContain(ko.cart.productUnavailable);
    expect(container.textContent).not.toContain(ko.cart.loadFailed);
    expect(container.querySelector('[role="status"]')?.textContent).toContain('2,400원');
    expect(container.textContent).toContain(ko.cart.guestSubtotalNote);

    act(() =>
      container
        .querySelector<HTMLButtonElement>(`button[aria-label="${ko.cart.increase}"]`)!
        .click(),
    );
    expect(container.querySelector('[role="status"]')?.textContent).toContain('3,600원');
    expect(container.querySelector('a[href="/login?next=%2Fcart"]')?.textContent).toBe(
      ko.cart.login,
    );
    expect(apiFetch.mock.calls).toEqual([['/api/v1/products/1'], ['/api/v1/products/2']]);
  });

  it.each([
    { name: '네트워크 오류', error: new Error('load failed') },
    { name: '일반 404', error: new ApiError('notFound', 404, null, null) },
    { name: '게이트웨이 404', error: new ApiError('notFound', 404, 'GATEWAY_001', null) },
  ])('$name에서 합계를 숨기고, 재시도에 성공하면 USD 합계를 표시한다', async ({ error }) => {
    apiFetch
      .mockResolvedValueOnce(product(first, { amount: 450, currency: 'USD' }))
      .mockRejectedValueOnce(error)
      .mockResolvedValueOnce(product(second, { amount: 209, currency: 'USD' }));

    await render([first, second], 'en');
    expect(container.textContent).toContain(en.cart.loadFailed);
    expect(container.textContent).not.toContain(en.cart.guestSubtotal);

    const retry = Array.from(container.querySelectorAll('button')).find(
      (button) => button.textContent === en.cart.reload,
    );
    await act(async () => retry!.click());
    expect(container.textContent).not.toContain(en.cart.loadFailed);
    expect(container.querySelector('[role="status"]')?.textContent).toContain('$13.18');
    expect(container.textContent).toContain(en.cart.guestSubtotal);
    expect(apiFetch.mock.calls).toEqual([
      ['/api/v1/products/1'],
      ['/api/v1/products/2'],
      ['/api/v1/products/2'],
    ]);
  });
});
