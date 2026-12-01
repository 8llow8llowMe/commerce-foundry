import type { Money } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { guestSubtotal } from './guest-subtotal';

type Line = Parameters<typeof guestSubtotal>[0][number];

const krw = (amount: number): Money => ({ amount, currency: 'KRW' });
const usd = (amount: number): Money => ({ amount, currency: 'USD' });
const line = (overrides: Partial<Line> = {}): Line => ({
  quantity: 1,
  quantityExceeded: false,
  unitPrice: krw(1000),
  status: { code: 'ON_SALE', name: '판매 중', description: '' },
  ...overrides,
});

describe('비회원 장바구니 예상 상품 합계', () => {
  it('구매 가능한 줄의 SKU 단가에 현재 수량을 곱해 합산한다', () => {
    const subtotal = guestSubtotal([
      line({ quantity: 3 }),
      line({ unitPrice: krw(250), quantity: 2 }),
      line({ status: { code: 'SOLD_OUT', name: '품절', description: '' }, unitPrice: usd(250) }),
      line({ quantityExceeded: true, quantity: 4, unitPrice: krw(3000) }),
      line({ status: null, unitPrice: null }),
    ]);
    expect(subtotal).toEqual(krw(3500));
  });

  it('달러는 센트로 계산하고 무료 상품의 0원도 유효하다', () => {
    expect(guestSubtotal([line({ unitPrice: usd(899), quantity: 2 })])).toEqual(usd(1798));
    expect(guestSubtotal([line({ unitPrice: krw(0), quantity: 3 })])).toEqual(krw(0));
  });

  it('구매할 수 있는 줄이 없거나 통화가 섞이면 합계가 없다', () => {
    expect(guestSubtotal([line({ quantityExceeded: true })])).toBeNull();
    expect(guestSubtotal([line({ unitPrice: krw(0) }), line({ unitPrice: usd(0) })])).toBeNull();
  });

  it.each([null, krw(-1), krw(0.5), krw(Number.MAX_SAFE_INTEGER + 1)])(
    '구매 가능한 줄의 단가가 없거나 유효하지 않으면 합계가 없다 (%o)',
    (unitPrice) => {
      expect(guestSubtotal([line(), line({ unitPrice })])).toBeNull();
    },
  );

  it('줄 금액이나 전체 합계가 안전한 범위를 넘으면 합계가 없다', () => {
    const max = line({ unitPrice: krw(Number.MAX_SAFE_INTEGER) });
    expect(guestSubtotal([{ ...max, quantity: 2 }])).toBeNull();
    expect(guestSubtotal([max, line()])).toBeNull();
  });
});
