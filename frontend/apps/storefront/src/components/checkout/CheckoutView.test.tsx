// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it, vi } from 'vitest';
import { SessionProvider } from '@/components/auth/SessionProvider';
import { CartView } from '@/components/cart/CartView';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { ADDRESSES_PATH, type ShippingAddressList } from '@/lib/account/types';
import { CART_PATH, type CartResponse } from '@/lib/cart/types';
import { ORDERS_PATH } from '@/lib/checkout/order';
import { QUOTES_PATH, type OrderQuote } from '@/lib/checkout/quote';
import { en } from '@/lib/i18n/dictionaries/en';
import { CheckoutView } from './CheckoutView';

const router = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));

const usd = (amount: number) => ({ amount, currency: 'USD' as const });
const item = {
  skuId: '9007199254740993',
  productId: '42',
  productName: 'Sample item',
  optionName: '',
  quantity: 1,
  unitPrice: usd(1007),
  lineAmount: usd(1007),
  customOrder: false,
  customOptions: [],
};
const cart: CartResponse = {
  items: [
    {
      ...item,
      itemId: '1',
      status: { code: 'ON_SALE', name: 'On sale', description: '' },
      maxQuantityPerOrder: null,
      quantityExceeded: false,
    },
  ],
  totalAmount: item.lineAmount,
  purchasableCount: 1,
};

const canada = { countryCode: 'CA', postalCode: 'K1A 0B1' };
const unitedStates = { countryCode: 'US', postalCode: '10001' };
const address = {
  label: null,
  recipientName: 'Sample recipient',
  recipientPhone: '+12025550100',
  addressLine1: '1 Sample Way',
  addressLine2: null,
  city: 'Sample city',
  stateProvince: null,
};
const addresses: ShippingAddressList = {
  addresses: [
    { ...address, ...canada, addressId: '1', isDefault: true },
    { ...address, ...unitedStates, addressId: '2', isDefault: false },
  ],
  maxCount: 20,
};

function quote(total: number): OrderQuote {
  const fee = usd(total - item.lineAmount.amount);
  return {
    currency: 'USD',
    items: [item],
    amounts: { itemsAmount: item.lineAmount, shippingFee: fee, totalAmount: usd(total) },
    shipping: {
      scope: 'INTERNATIONAL',
      baseFee: fee,
      freeShippingApplied: false,
      remoteAreaSurcharge: usd(0),
      remoteAreaName: null,
      freeShippingThreshold: null,
      weightFee: usd(0),
      shippingZoneName: 'Sample zone',
    },
  };
}

function reply(dataBody: unknown, status = 200) {
  return Response.json({ dataHeader: { success: status < 400 }, dataBody }, { status });
}

it('배송지를 되돌려도 최신 USD 견적이 성공할 때까지 이전 총액과 주문을 막는다', async () => {
  const resolveQuote: ((response: Response) => void)[] = [];
  const fetchMock = vi.fn<typeof fetch>(async (path, init) => {
    const method = init?.method ?? 'GET';
    if (path === CART_PATH && method === 'GET') return reply(cart);
    if (path === ADDRESSES_PATH && method === 'GET') return reply(addresses);
    if (path === QUOTES_PATH && method === 'POST') {
      return new Promise<Response>((resolve) => {
        resolveQuote.push(resolve);
      });
    }
    throw new Error(`Unexpected fixture request: ${method} ${String(path)}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const container = document.createElement('div');
  document.body.append(container);
  const root = createRoot(container);
  const t = en.checkout;
  const button = (label: string) =>
    [...container.querySelectorAll('button')].find((element) => element.textContent === label)!;
  const selectAddress = (id: string) =>
    act(async () => container.querySelector<HTMLInputElement>(`input[value="${id}"]`)!.click());
  const total = () => container.querySelector('aside [role="status"]')?.textContent;
  const expectPendingQuote = () => {
    expect(button(t.placeOrder).disabled).toBe(true);
    expect(total()).toBe('');
    expect(container.querySelector('aside dl')).toBeNull();
    expect(container.textContent).toContain(t.calculating);
  };

  try {
    await act(async () => {
      root.render(
        <LocaleProvider locale="en" prefix="/en" dict={en}>
          <CheckoutView shippableCountries={['CA', 'US']} />
        </LocaleProvider>,
      );
    });
    await act(async () => resolveQuote[0]!(reply(quote(1111))));
    expect(total()).toBe('Total $11.11');
    expect(button(t.placeOrder).disabled).toBe(false);

    await selectAddress('2');
    expectPendingQuote();
    await selectAddress('1');
    expectPendingQuote();

    await act(async () => resolveQuote[2]!(reply(null, 503)));
    expect(container.querySelector('aside [role="alert"]')?.textContent).toContain(t.quoteFailed);
    expect(total()).toBe('');
    expect(button(t.placeOrder).disabled).toBe(true);

    await act(async () => button(t.recalculate).click());
    expectPendingQuote();
    await act(async () => resolveQuote[3]!(reply(quote(4444))));
    expect(total()).toBe('Total $44.44');
    await act(async () => resolveQuote[1]!(reply(quote(2222))));
    expect(total()).toBe('Total $44.44');
    expect(container.querySelector('aside dl')?.textContent).toContain('$44.44');
    expect(container.querySelector('aside [role="alert"]')).toBeNull();
    expect(button(t.placeOrder).disabled).toBe(false);

    expect(fetchMock.mock.calls.map(([path, init]) => [path, init?.method ?? 'GET'])).toEqual([
      [CART_PATH, 'GET'],
      [ADDRESSES_PATH, 'GET'],
      ...Array.from({ length: 4 }, () => [QUOTES_PATH, 'POST']),
    ]);
    expect(fetchMock.mock.calls.slice(2).map(([, init]) => JSON.parse(String(init?.body)))).toEqual(
      [canada, unitedStates, canada, canada].map((destination) => ({
        items: [{ skuId: item.skuId, quantity: item.quantity }],
        destination,
      })),
    );
  } finally {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  }
});

it('영문 장바구니에서 주문서를 열고 주문이 거절돼도 USD 센트 금액을 유지한다', async () => {
  const fetchMock = vi.fn<typeof fetch>(async (path, init) => {
    const method = init?.method ?? 'GET';
    if (path === CART_PATH && method === 'GET') return reply(cart);
    if (path === ADDRESSES_PATH && method === 'GET') return reply(addresses);
    if (path === QUOTES_PATH && method === 'POST') return reply(quote(1008));
    if (path === ORDERS_PATH && method === 'POST') {
      return Response.json(
        { dataHeader: { success: false, resultCode: 'ORDER_065' }, dataBody: null },
        { status: 409 },
      );
    }
    throw new Error(`Unexpected fixture request: ${method} ${String(path)}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  router.replace.mockClear();
  const container = document.createElement('div');
  document.body.append(container);
  const root = createRoot(container);

  function renderPage(checkout: boolean) {
    root.render(
      <LocaleProvider locale="en" prefix="/en" dict={en}>
        <SessionProvider signedIn>
          {checkout ? (
            <CheckoutView shippableCountries={['CA', 'US']} />
          ) : (
            <CartView freeShipping={null} />
          )}
        </SessionProvider>
      </LocaleProvider>,
    );
  }

  try {
    await act(async () => renderPage(false));
    expect(container.querySelector('li')?.textContent).toContain('$10.07');
    const subtotal = [...container.querySelectorAll('span')].find(
      (label) => label.textContent === 'Subtotal',
    );
    expect(subtotal?.nextElementSibling?.textContent).toBe('$10.07');
    expect(container.textContent).not.toMatch(/₩|KRW/);
    const checkoutLink = [...container.querySelectorAll('a')].find(
      (link) => link.textContent === 'Checkout',
    )!;
    expect(checkoutLink.getAttribute('href')).toBe('/en/checkout');
    // jsdom에서 문서 이동을 가로채 주문서 컴포넌트를 렌더링한다.
    checkoutLink.addEventListener(
      'click',
      (event) => {
        event.preventDefault();
        renderPage(true);
      },
      { once: true },
    );
    await act(async () => checkoutLink.click());

    const summary = container.querySelector('aside')!;
    const totals = () =>
      [...summary.querySelectorAll('dt')].map((label) => [
        label.textContent,
        label.nextElementSibling?.textContent,
      ]);
    const expectedTotals = [
      ['Subtotal', '$10.07'],
      ['Shipping', '$0.01'],
      ['Total', '$10.08'],
    ];
    expect(container.querySelector('[aria-labelledby="checkout-items"] li')?.textContent).toContain(
      '$10.07',
    );
    expect(totals()).toEqual(expectedTotals);
    const placeOrder = [...summary.querySelectorAll('button')].find(
      (button) => button.textContent === 'Place order',
    )!;
    expect(placeOrder.disabled).toBe(false);
    await act(async () => placeOrder.click());

    expect(summary.querySelector('[role="alert"]')?.textContent).toBe(
      'USD orders aren’t available yet.',
    );
    expect(totals()).toEqual(expectedTotals);
    expect(container.textContent).not.toMatch(/₩|KRW/);
    expect(router.replace).not.toHaveBeenCalled();
    expect(fetchMock.mock.calls.map(([path, init]) => [path, init?.method ?? 'GET'])).toEqual([
      [CART_PATH, 'GET'],
      [CART_PATH, 'GET'],
      [ADDRESSES_PATH, 'GET'],
      [QUOTES_PATH, 'POST'],
      [ORDERS_PATH, 'POST'],
    ]);
    const orderRequest = fetchMock.mock.calls[4]?.[1];
    expect(JSON.parse(String(orderRequest?.body))).toMatchObject({
      items: [{ skuId: item.skuId, quantity: item.quantity }],
      expectedTotalAmount: { amount: 1008, currency: 'USD' },
    });
  } finally {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  }
});
