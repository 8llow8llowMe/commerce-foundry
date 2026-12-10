import { describe, expect, it } from 'vitest';
import { LIST_PRICE_NOT_HIGHER, PRICE_REQUIRED } from './create';
import { pricingFormOf, pricingRequest, samePricing } from './pricing';
import { adminProduct } from './test-fixtures';

describe('가격 수정', () => {
  it('상세 금액을 입력 칸 표기로 채운다(USD 는 소수 둘째 자리)', () => {
    expect(pricingFormOf(adminProduct())).toEqual({ salePrice: '129000', listPrice: '159000' });
    expect(
      pricingFormOf(
        adminProduct({ salePrice: { amount: 8950, currency: 'USD' }, listPrice: null }),
      ),
    ).toEqual({ salePrice: '89.50', listPrice: '' });
  });

  it('정가를 비우면 null 로 지우고 통화는 상품 통화다', () => {
    expect(pricingRequest({ salePrice: '99,000', listPrice: '' }, 'KRW', 3)).toEqual({
      ok: true,
      request: { version: 3, salePrice: { amount: 99000, currency: 'KRW' }, listPrice: null },
    });
  });

  it('판매가 필수, 정가는 판매가보다 높아야 한다', () => {
    expect(pricingRequest({ salePrice: '', listPrice: '' }, 'KRW', 0)).toEqual({
      ok: false,
      errors: { salePrice: [PRICE_REQUIRED] },
    });
    expect(pricingRequest({ salePrice: '100', listPrice: '100' }, 'KRW', 0)).toEqual({
      ok: false,
      errors: { listPrice: [LIST_PRICE_NOT_HIGHER] },
    });
  });

  it('최소 단위 금액이 같으면 표시가 달라도 미변경으로 본다', () => {
    const usd = adminProduct({
      salePrice: { amount: 8950, currency: 'USD' },
      listPrice: { amount: 120050, currency: 'USD' },
    });
    expect(samePricing({ salePrice: ' 89.5 ', listPrice: '1,200.5' }, usd)).toBe(true);
    expect(samePricing({ salePrice: '89.50', listPrice: '' }, usd)).toBe(false);
    expect(samePricing({ salePrice: '89.500', listPrice: '1200.50' }, usd)).toBe(false);
    expect(samePricing({ salePrice: '129,000', listPrice: '159,000' }, adminProduct())).toBe(true);
  });

  it('USD 소수 입력을 센트로 보내고 불완전한 입력은 거절한다', () => {
    expect(pricingRequest({ salePrice: '0.05', listPrice: '1,200.5' }, 'USD', 7)).toEqual({
      ok: true,
      request: {
        version: 7,
        salePrice: { amount: 5, currency: 'USD' },
        listPrice: { amount: 120050, currency: 'USD' },
      },
    });
    for (const salePrice of ['12.', '12.345']) {
      expect(pricingRequest({ salePrice, listPrice: '' }, 'USD', 7)).toMatchObject({
        ok: false,
        errors: { salePrice: [expect.stringContaining('소수 둘째 자리')] },
      });
    }
  });
});
