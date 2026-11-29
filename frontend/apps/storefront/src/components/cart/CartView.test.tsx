// @vitest-environment jsdom
// 가입 · 로그인 직후 장바구니(#876) — 병합과 회원 장바구니 읽기가 실제 렌더에서 맞물리는지 본다.
// apiFetch 는 가짜로 두고 응답 도착 순서를 시험이 정한다.
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { CartResponse } from '@/lib/cart/types';
import { ko } from '@/lib/i18n/dictionaries/ko';

const apiFetch = vi.hoisted(() => vi.fn());
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
// 실제 라우터처럼 렌더마다 같은 객체다 — 바뀌면 읽기 콜백이 새로 만들어져 다시 읽는다
const router = vi.hoisted(() => ({ refresh: () => {} }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
// next/link 는 앱 라우터 없이 그릴 수 없다 — 링크 모양만 본다
vi.mock('@/components/i18n/Link', () => ({
  Link: ({ href, children }: { href: string; children: ReactNode }) => (
    <a href={href}>{children}</a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

type Signal = typeof import('@/lib/cart/merge-signal');
let signal: Signal;
let container: HTMLDivElement;
let root: Root;

const PRODUCT = '담아 둔 저고리';
const EMPTY: CartResponse = { items: [], totalAmount: null, purchasableCount: 0 };
const FILLED: CartResponse = {
  items: [
    {
      itemId: '1',
      skuId: '11',
      productId: '10',
      productName: PRODUCT,
      optionName: null,
      quantity: 1,
      unitPrice: { amount: 50000, currency: 'KRW' },
      lineAmount: { amount: 50000, currency: 'KRW' },
      status: { code: 'ON_SALE', name: '판매중', description: '' },
      maxQuantityPerOrder: null,
      customOrder: false,
      customOptions: [],
      quantityExceeded: false,
    },
  ],
  totalAmount: { amount: 50000, currency: 'KRW' },
  purchasableCount: 1,
};

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

/** 쌓인 마이크로태스크(응답 처리 · 상태 반영)를 비운다 */
const flush = () =>
  act(async () => {
    for (let i = 0; i < 5; i += 1) await Promise.resolve();
  });

async function renderSignedInCart() {
  // 모듈 상태를 시험마다 새로 시작하므로 화면 모듈도 같은 인스턴스를 쓰게 함께 다시 읽는다
  const [{ CartView }, { SessionProvider }, { LocaleProvider }] = await Promise.all([
    import('./CartView'),
    import('@/components/auth/SessionProvider'),
    import('@/components/i18n/LocaleProvider'),
  ]);
  await act(async () => {
    root.render(
      <LocaleProvider locale="ko" prefix="" dict={ko}>
        <SessionProvider signedIn>
          <CartView freeShipping={null} />
        </SessionProvider>
      </LocaleProvider>,
    );
  });
}

beforeEach(async () => {
  vi.resetModules();
  apiFetch.mockReset();
  signal = await import('@/lib/cart/merge-signal');
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
});

describe('가입 · 로그인 직후 회원 장바구니(#876)', () => {
  it('병합이 진행 중일 때 장바구니가 뜨면 병합이 끝난 뒤 읽어 담은 상품을 보인다', async () => {
    const merge = deferred<string>();
    void signal.trackCartMerge(merge.promise);
    apiFetch.mockResolvedValue(FILLED);

    await renderSignedInCart();
    expect(apiFetch).not.toHaveBeenCalled();

    merge.resolve('merged');
    await flush();
    act(() => signal.markCartMerged());
    await flush();

    expect(container.textContent).toContain(PRODUCT);
    expect(container.textContent).not.toContain(ko.cart.empty);
  });

  it('가입 화면에서 병합이 이미 끝난 뒤 장바구니가 떠도 담은 상품을 보인다', async () => {
    signal.markCartMerged();
    apiFetch.mockResolvedValue(FILLED);

    await renderSignedInCart();
    await flush();

    expect(container.textContent).toContain(PRODUCT);
  });

  it('병합 전에 나간 읽기(빈 장바구니)가 병합 뒤 읽기보다 늦게 와도 담은 상품이 남는다', async () => {
    const stale = deferred<CartResponse>();
    apiFetch.mockReturnValueOnce(stale.promise).mockResolvedValueOnce(FILLED);

    await renderSignedInCart();
    act(() => signal.markCartMerged());
    await flush();
    expect(apiFetch).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain(PRODUCT);

    stale.resolve(EMPTY);
    await flush();
    expect(container.textContent).toContain(PRODUCT);
    expect(apiFetch).toHaveBeenCalledTimes(2);
  });
});
