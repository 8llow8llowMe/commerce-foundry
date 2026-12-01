import type { Money } from '@cf/api-client';
import type { CartLineView } from './line-view';

export function isGuestPrice(price: Money | null): price is Money {
  return (
    price != null &&
    (price.currency === 'KRW' || price.currency === 'USD') &&
    Number.isSafeInteger(price.amount) &&
    price.amount >= 0
  );
}

/** 비회원 화면 전용 예상 금액이다. 모든 상품 상세 조회가 끝난 줄만 받는다. */
export function guestSubtotal(
  lines: readonly Pick<CartLineView, 'status' | 'quantityExceeded' | 'quantity' | 'unitPrice'>[],
): Money | null {
  let currency: Money['currency'] | null = null;
  let amount = 0;

  for (const { status, quantityExceeded, quantity, unitPrice } of lines) {
    if (status?.code !== 'ON_SALE' || quantityExceeded) continue;
    if (!isGuestPrice(unitPrice) || !Number.isSafeInteger(quantity) || quantity < 1) return null;
    if (currency !== null && currency !== unitPrice.currency) return null;

    const lineAmount = unitPrice.amount * quantity;
    if (!Number.isSafeInteger(lineAmount) || !Number.isSafeInteger(amount + lineAmount))
      return null;
    amount += lineAmount;
    currency = unitPrice.currency;
  }

  return currency === null ? null : { amount, currency };
}
