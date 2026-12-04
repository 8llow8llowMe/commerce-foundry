import { describe, expect, it } from 'vitest';
import {
  lowStockApiPath,
  lowStockFlags,
  lowStockHref,
  lowStockOptionLabel,
  parseLowStockList,
  parseLowStockQuery,
  type LowStockItem,
} from './low';

const ok = { code: 'ON_SALE', name: '판매중', description: '' };

const item = (patch: Partial<LowStockItem> = {}): LowStockItem => ({
  skuId: '11',
  productId: '5',
  productName: '예시 상품',
  optionValueKey: '41:52',
  availableQuantity: 2,
  thresholdQuantity: 5,
  productVisible: true,
  productSaleStatus: ok,
  skuSaleStatus: ok,
  policyUpdatedAt: '2026-12-01T00:00:00Z',
  ...patch,
});

const page = (contents: unknown[]) => ({
  contents,
  page: 0,
  size: 20,
  totalElements: contents.length,
  totalPages: 1,
});

describe('품절 임박 조회 조건', () => {
  it('page 는 0 이상의 정수만 받고 나머지는 첫 페이지로 본다', () => {
    expect(parseLowStockQuery({ page: '3' })).toEqual({ page: 3 });
    expect(parseLowStockQuery({ page: ['2', '9'] })).toEqual({ page: 2 });
    for (const bad of ['-1', '1.5', 'x', '', '1234567', undefined]) {
      expect(parseLowStockQuery({ page: bad })).toEqual({ page: 0 });
    }
    expect(parseLowStockQuery({})).toEqual({ page: 0 });
  });

  it('주소와 API 경로를 만든다', () => {
    expect(lowStockHref({ page: 0 })).toBe('/stocks/low');
    expect(lowStockHref({ page: 2 })).toBe('/stocks/low?page=2');
    expect(lowStockApiPath({ page: 2 })).toBe('/api/v1/admin/stocks/low?page=2&size=20');
  });
});

describe('품절 임박 응답 검증', () => {
  it('정상 응답은 그대로 돌려준다', () => {
    expect(parseLowStockList(page([item()]))?.contents).toEqual([item()]);
    expect(parseLowStockList(page([]))?.totalElements).toBe(0);
  });

  it.each([
    ['null', null],
    ['목록 아님', { ...page([]), contents: {} }],
    ['건수 음수', { ...page([]), totalElements: -1 }],
    ['페이지 누락', { contents: [], size: 20, totalElements: 0, totalPages: 0 }],
    ['수량 문자열', page([{ ...item(), availableQuantity: '2' }])],
    ['상태 누락', page([{ ...item(), skuSaleStatus: null }])],
    ['아이디 숫자', page([{ ...item(), skuId: 11 }])],
    ['숨김 여부 누락', page([{ ...item(), productVisible: undefined }])],
  ])('모양이 다르면 null (%s)', (_name, value) => {
    expect(parseLowStockList(value)).toBeNull();
  });
});

describe('품절 임박 표시', () => {
  it('모두 정상이면 상태를 보이지 않는다', () => {
    expect(lowStockFlags(item())).toEqual([]);
  });

  it('숨김과 정상이 아닌 판매 상태는 서버 이름으로 보인다', () => {
    const stop = { code: 'STOP_SELLING', name: '판매 종료', description: '' };
    expect(
      lowStockFlags(item({ productVisible: false, productSaleStatus: stop, skuSaleStatus: stop })),
    ).toEqual(['상품 숨김', '상품 판매 종료', '옵션 판매 종료']);
  });

  it('옵션 값 아이디 대신 옵션 여부만 알린다', () => {
    expect(lowStockOptionLabel({ optionValueKey: '' })).toBe('옵션 없음');
    expect(lowStockOptionLabel({ optionValueKey: '41:52' })).toBe('옵션 SKU');
  });
});
