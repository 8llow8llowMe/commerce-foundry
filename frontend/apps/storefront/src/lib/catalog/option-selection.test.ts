import { describe, expect, it } from 'vitest';
import {
  displayPrice,
  hasNotSoldSkus,
  isSoldInCurrency,
  optionSummary,
  optionValueState,
  resolveSku,
  selectOption,
} from './option-selection';
import type { ProductDetail, ProductOptionGroup, ProductSku, SaleStatusCode } from './types';

const krw = (amount: number) => ({ amount, currency: 'KRW' as const });
const status = (code: SaleStatusCode) => ({ code, name: code, description: '' });

// 색상(아이보리 · 먹색) × 사이즈(S · M · L)
const GROUPS: ProductOptionGroup[] = [
  {
    optionGroupId: 'color',
    name: '색상',
    displayOrder: 0,
    values: [
      { optionValueId: 'ivory', name: '아이보리', displayOrder: 0 },
      { optionValueId: 'ink', name: '먹색', displayOrder: 1 },
    ],
  },
  {
    optionGroupId: 'size',
    name: '사이즈',
    displayOrder: 1,
    values: [
      { optionValueId: 's', name: 'S', displayOrder: 0 },
      { optionValueId: 'm', name: 'M', displayOrder: 1 },
      { optionValueId: 'l', name: 'L', displayOrder: 2 },
    ],
  },
];

const sku = (
  skuId: string,
  optionValueIds: string[],
  additional: number,
  code: SaleStatusCode = 'ON_SALE',
): ProductSku => ({
  skuId,
  optionValueIds,
  additionalPrice: krw(additional),
  salePrice: krw(129000 + additional),
  saleStatus: status(code),
});

const SKUS: ProductSku[] = [
  sku('ivory-s', ['ivory', 's'], 0),
  sku('ivory-m', ['ivory', 'm'], 0, 'SOLD_OUT'),
  sku('ivory-l', ['ivory', 'l'], 10000),
  sku('ink-s', ['ink', 's'], 0, 'STOP_SELLING'),
  sku('ink-m', ['ink', 'm'], 0),
  // 먹색 L 조합은 없다
];

const product = (overrides: Partial<ProductDetail> = {}): ProductDetail => ({
  productId: '1',
  name: '윤금 드레스',
  summary: null,
  categoryPath: [],
  thumbnail: null,
  images: [],
  descriptionHtml: null,
  salePrice: krw(129000),
  listPrice: krw(159000),
  discountRate: 18,
  saleStatus: status('ON_SALE'),
  maxQuantityPerOrder: null,
  optionGroups: GROUPS,
  skus: SKUS,
  customOrder: null,
  preorder: null,
  ...overrides,
});

describe('resolveSku', () => {
  it('모든 그룹을 고르면 그 조합의 SKU 를 찾는다', () => {
    expect(resolveSku(GROUPS, SKUS, { color: 'ivory', size: 'l' })?.skuId).toBe('ivory-l');
  });

  it('덜 골랐거나 없는 조합이면 null 이다', () => {
    expect(resolveSku(GROUPS, SKUS, { color: 'ivory' })).toBeNull();
    expect(resolveSku(GROUPS, SKUS, { color: 'ink', size: 'l' })).toBeNull();
  });

  it('옵션 없는 상품은 빈 선택으로 하나뿐인 SKU 를 찾는다', () => {
    const only = sku('only', [], 0);
    expect(resolveSku([], [only], {})?.skuId).toBe('only');
  });
});

describe('optionValueState', () => {
  it('아무것도 안 골랐으면 그 값이 들어간 SKU 중 판매중이 있는지로 본다', () => {
    expect(optionValueState(SKUS, {}, 'color', 'ivory')).toBe('available');
    expect(optionValueState(SKUS, {}, 'size', 'm')).toBe('available'); // ink-m 판매중
    expect(optionValueState(SKUS, {}, 'size', 'l')).toBe('available');
  });

  it('다른 그룹의 선택과 함께 본다 — 품절 · 판매 종료 · 없는 조합', () => {
    expect(optionValueState(SKUS, { color: 'ivory' }, 'size', 'm')).toBe('soldOut');
    expect(optionValueState(SKUS, { color: 'ink' }, 'size', 's')).toBe('unavailable');
    expect(optionValueState(SKUS, { color: 'ink' }, 'size', 'l')).toBe('unavailable');
    expect(optionValueState(SKUS, { size: 'l' }, 'color', 'ink')).toBe('unavailable');
  });

  it('같은 그룹의 현재 선택은 무시하고 바꿀 값으로 본다', () => {
    expect(optionValueState(SKUS, { color: 'ivory', size: 's' }, 'size', 'm')).toBe('soldOut');
    expect(optionValueState(SKUS, { color: 'ivory', size: 'm' }, 'size', 'l')).toBe('available');
  });
});

describe('optionSummary', () => {
  it('고르기 전에는 그룹마다 지금 살 수 있는 값만 보인다', () => {
    expect(optionSummary(GROUPS, SKUS, {})).toEqual([
      { groupId: 'color', name: '색상', values: ['아이보리', '먹색'], selected: false },
      // 아이보리 M 은 품절이지만 먹색 M 이 판매중이라 M 도 남는다
      { groupId: 'size', name: '사이즈', values: ['S', 'M', 'L'], selected: false },
    ]);
  });

  it('고른 그룹은 그 값 하나, 나머지는 함께 살 수 있는 값만 보인다', () => {
    expect(optionSummary(GROUPS, SKUS, { color: 'ink' })).toEqual([
      { groupId: 'color', name: '색상', values: ['먹색'], selected: true },
      { groupId: 'size', name: '사이즈', values: ['M'], selected: false },
    ]);
  });

  it('살 수 있는 값이 없는 그룹은 뺀다', () => {
    const soldOut = SKUS.map((item) => ({ ...item, saleStatus: status('SOLD_OUT') }));
    expect(optionSummary(GROUPS, soldOut, {})).toEqual([]);
  });

  it('옵션 없는 상품은 빈 배열이다', () => {
    expect(optionSummary([], [sku('only', [], 0)], {})).toEqual([]);
  });
});

describe('selectOption', () => {
  it('값을 고르고 다른 그룹 선택은 그대로 둔다', () => {
    expect(selectOption(SKUS, { color: 'ivory' }, 'size', 'l')).toEqual({
      color: 'ivory',
      size: 'l',
    });
  });

  it('새 값과 함께 살 수 없게 된 다른 그룹의 선택은 푼다', () => {
    // 먹색 L 은 없다 → 먹색을 고른 상태에서 L 을 누르면 색상 선택이 풀린다
    expect(selectOption(SKUS, { color: 'ink' }, 'size', 'l')).toEqual({ size: 'l' });
  });

  it('원래 선택 객체는 바꾸지 않는다', () => {
    const before = { color: 'ink' };
    selectOption(SKUS, before, 'size', 'l');
    expect(before).toEqual({ color: 'ink' });
  });
});

describe('displayPrice', () => {
  it('SKU 를 정하기 전에는 상품 최저가 · 정가 · 할인율에 옵션 추가금이 있으면 from', () => {
    expect(displayPrice(product(), null)).toEqual({
      salePrice: krw(129000),
      listPrice: krw(159000),
      discountRate: 18,
      from: true,
    });
    expect(displayPrice(product({ skus: [sku('a', [], 0)] }), null).from).toBe(false);
  });

  it('가격 범위에는 품절 SKU가 들어가고 판매 종료 SKU는 빠진다', () => {
    const base = sku('base', ['s'], 0);
    const stopped = sku('stopped', ['m'], 10000, 'STOP_SELLING');
    const soldOut = sku('soldout', ['l'], 10000, 'SOLD_OUT');
    expect(displayPrice(product({ skus: [base, stopped] }), null).from).toBe(false);
    expect(displayPrice(product({ skus: [base, stopped, soldOut] }), null).from).toBe(true);
  });

  it('옵션 없는 판매 종료 SKU는 상품 가격과 할인율을 바꾸지 않는다', () => {
    const stopped = sku('stopped', [], 10000, 'STOP_SELLING');
    expect(
      displayPrice(product({ saleStatus: status('STOP_SELLING'), skus: [stopped] }), stopped),
    ).toEqual({
      salePrice: krw(129000),
      listPrice: krw(159000),
      discountRate: 18,
      from: false,
    });
  });

  it('SKU 를 정하면 그 SKU 의 서버 판매가를 그대로 쓴다', () => {
    const ivoryL = SKUS[2]!;
    expect(displayPrice(product(), ivoryL)).toEqual({
      salePrice: krw(139000),
      listPrice: null,
      discountRate: null,
      from: false,
    });
  });

  it('SKU 판매가가 상품 표시가와 같을 때만 정가 · 할인율을 붙인다', () => {
    expect(displayPrice(product(), SKUS[0]!)).toMatchObject({
      salePrice: krw(129000),
      listPrice: krw(159000),
      discountRate: 18,
    });
  });
});

// 명시 통화(`?currency=USD`) 응답 — 그 통화로 팔지 않는 SKU 는 가격이 null 이고 soldInCurrency=false 다(#20 C1 · C3)
const usd = (amount: number) => ({ amount, currency: 'USD' as const });
const usdSku = (
  skuId: string,
  optionValueIds: string[],
  additional: number,
  code: SaleStatusCode = 'ON_SALE',
): ProductSku => ({
  skuId,
  optionValueIds,
  additionalPrice: usd(additional),
  salePrice: usd(9900 + additional),
  saleStatus: status(code),
  soldInCurrency: true,
});
const notSold = (
  skuId: string,
  optionValueIds: string[],
  code: SaleStatusCode = 'ON_SALE',
): ProductSku => ({
  skuId,
  optionValueIds,
  additionalPrice: null,
  salePrice: null,
  saleStatus: status(code),
  soldInCurrency: false,
});

describe('isSoldInCurrency · hasNotSoldSkus', () => {
  it('soldInCurrency 가 없는 지금 응답(통화 미지정)은 모두 판다', () => {
    expect(SKUS.every(isSoldInCurrency)).toBe(true);
    expect(hasNotSoldSkus(SKUS)).toBe(false);
  });

  it('soldInCurrency=false 이거나 가격이 null 이면 팔지 않는다', () => {
    expect(isSoldInCurrency(usdSku('a', [], 0))).toBe(true);
    expect(isSoldInCurrency(notSold('b', []))).toBe(false);
    expect(isSoldInCurrency({ ...usdSku('c', [], 0), salePrice: null })).toBe(false);
    expect(isSoldInCurrency({ ...usdSku('d', [], 0), soldInCurrency: false })).toBe(false);
    expect(hasNotSoldSkus([usdSku('a', [], 0), notSold('b', [])])).toBe(true);
  });

  it('hasNotSoldSkus 는 notSold 판정과 같이 판매 종료인 미지원 SKU 를 세지 않는다', () => {
    const skus = [usdSku('a', ['s'], 0), notSold('b', ['l'], 'STOP_SELLING')];
    expect(hasNotSoldSkus(skus)).toBe(false);
    expect(optionValueState(skus, {}, 'size', 'l')).toBe('unavailable');
    expect(hasNotSoldSkus([...skus, notSold('c', ['m'], 'SOLD_OUT')])).toBe(true);
  });
});

describe('optionValueState — 그 통화로 팔지 않는 SKU(notSold)', () => {
  // 아이보리 S · M 은 USD 로 팔고(M 품절), L 은 USD 미지원. 먹색은 S 판매 종료(미지원) · M 미지원(품절)
  const MIXED: ProductSku[] = [
    usdSku('ivory-s', ['ivory', 's'], 0),
    usdSku('ivory-m', ['ivory', 'm'], 0, 'SOLD_OUT'),
    notSold('ivory-l', ['ivory', 'l']),
    notSold('ink-s', ['ink', 's'], 'STOP_SELLING'),
    notSold('ink-m', ['ink', 'm'], 'SOLD_OUT'),
  ];

  it('파는 SKU 의 판매중 · 품절이 미지원보다 앞선다', () => {
    expect(optionValueState(MIXED, {}, 'color', 'ivory')).toBe('available');
    // 사이즈 M: 아이보리 M(USD 품절) · 먹색 M(미지원) → 품절
    expect(optionValueState(MIXED, {}, 'size', 'm')).toBe('soldOut');
  });

  it('남은 것이 판매 종료가 아닌 미지원 SKU 면 notSold — 기본 통화에서 품절이어도 같다', () => {
    expect(optionValueState(MIXED, {}, 'size', 'l')).toBe('notSold');
    expect(optionValueState(MIXED, {}, 'color', 'ink')).toBe('notSold');
    expect(optionValueState(MIXED, { color: 'ink' }, 'size', 'm')).toBe('notSold');
  });

  it('미지원 SKU 가 판매 종료뿐이거나 조합이 없으면 unavailable', () => {
    expect(optionValueState(MIXED, { color: 'ink' }, 'size', 's')).toBe('unavailable');
    expect(optionValueState(MIXED, { color: 'ink' }, 'size', 'l')).toBe('unavailable');
  });

  it('살 수 있는 값 요약 · 선택 풀기도 notSold 를 살 수 없는 값으로 본다', () => {
    expect(optionSummary(GROUPS, MIXED, {})).toEqual([
      { groupId: 'color', name: '색상', values: ['아이보리'], selected: false },
      { groupId: 'size', name: '사이즈', values: ['S'], selected: false },
    ]);
    expect(selectOption(MIXED, { size: 'l' }, 'color', 'ivory')).toEqual({ color: 'ivory' });
  });

  it('색상을 먼저 고른 뒤 그 통화로 팔지 않는 조합의 사이즈를 고르면 색상 선택을 푼다', () => {
    // 아이보리 L 은 USD 미지원 → 아이보리를 고른 상태에서 L 을 누르면 색상이 풀린다
    expect(selectOption(MIXED, { color: 'ivory' }, 'size', 'l')).toEqual({ size: 'l' });
    // 파는 조합이면 그대로 둔다
    expect(selectOption(MIXED, { color: 'ivory' }, 'size', 's')).toEqual({
      color: 'ivory',
      size: 's',
    });
  });
});

describe('displayPrice — 가격이 null 인 SKU', () => {
  const usdProduct = (skus: ProductSku[]) =>
    product({ salePrice: usd(9900), listPrice: null, discountRate: null, skus });

  it('범위(from) 판정에서 미지원 SKU 를 빼고 던지지 않는다', () => {
    const base = usdSku('base', ['s'], 0);
    expect(displayPrice(usdProduct([base, notSold('l', ['l'])]), null)).toEqual({
      salePrice: usd(9900),
      listPrice: null,
      discountRate: null,
      from: false,
    });
    expect(
      displayPrice(usdProduct([base, notSold('l', ['l']), usdSku('m', ['m'], 1000)]), null).from,
    ).toBe(true);
  });

  it('미지원 SKU 가 정해져도 그 가격 대신 상품 가격을 보이고 다른 통화를 섞지 않는다', () => {
    const missing = notSold('l', ['l']);
    expect(displayPrice(usdProduct([usdSku('s', ['s'], 0), missing]), missing)).toEqual({
      salePrice: usd(9900),
      listPrice: null,
      discountRate: null,
      from: false,
    });
  });

  it('상품 가격과 통화가 다른 SKU 가격은 범위 판정에 쓰지 않는다', () => {
    expect(displayPrice(usdProduct([usdSku('s', ['s'], 0), sku('k', ['m'], 0)]), null).from).toBe(
      false,
    );
  });
});
