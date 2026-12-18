import type { Money } from '@cf/api-client';
import type { ProductDetail, ProductOptionGroup, ProductSku } from './types';

/** 옵션 그룹 id → 고른 옵션값 id */
export type OptionSelection = Record<string, string>;

/**
 * 화면에서 옵션값 버튼의 상태. notSold 는 명시 통화 조회에서 그 통화로 팔지 않는 SKU 만 남은 값이다(#20 C3) —
 * 품절 · 판매 종료(unavailable)와 다른 문구로 보인다. 통화 미지정 응답에는 생기지 않는다
 */
export type OptionValueState = 'available' | 'soldOut' | 'notSold' | 'unavailable';

/** 가격이 있는(그 통화로 파는) SKU. 통화 미지정 응답의 SKU 는 언제나 이 모양이다 */
export type PricedSku = ProductSku & { salePrice: Money };

/**
 * 이 SKU 를 지금 응답의 통화로 파는가. 명시 통화 요청에서 `soldInCurrency: false` 이거나 가격이 null 이면 아니다.
 * 필드가 없는 지금 응답(통화 미지정)은 가격이 늘 있어 true 다
 */
export function isSoldInCurrency(sku: ProductSku): sku is PricedSku {
  return sku.soldInCurrency !== false && sku.salePrice !== null;
}

/**
 * 이 SKU 가 옵션값을 notSold 로 만드는가 — 그 통화로 팔지 않고 판매 종료도 아니다.
 * `optionValueState` 의 notSold 판정과 `hasNotSoldSkus` 가 같이 쓴다(둘이 어긋나지 않게)
 */
function marksNotSold(sku: ProductSku): boolean {
  return !isSoldInCurrency(sku) && sku.saleStatus.code !== 'STOP_SELLING';
}

/**
 * 옵션 아래 안내 한 줄을 보일지 정한다 — notSold 로 보일 SKU(그 통화로 팔지 않고 판매 종료가 아닌 것)가 하나라도 있는가.
 * 판매 종료인 미지원 SKU 만 있으면 그 값은 선택 불가로 보이므로 안내하지 않는다
 */
export function hasNotSoldSkus(skus: ProductSku[]): boolean {
  return skus.some(marksNotSold);
}

const selectedValueIds = (selection: OptionSelection) => Object.values(selection);

function skusMatching(skus: ProductSku[], valueIds: string[]): ProductSku[] {
  return skus.filter((sku) => valueIds.every((id) => sku.optionValueIds.includes(id)));
}

/** 모든 그룹을 골랐을 때만 SKU 를 찾는다. 옵션 없는 상품은 SKU 하나가 바로 고른 것이다 */
export function resolveSku(
  groups: ProductOptionGroup[],
  skus: ProductSku[],
  selection: OptionSelection,
): ProductSku | null {
  if (groups.some((group) => !selection[group.optionGroupId])) return null;
  const ids = selectedValueIds(selection);
  return (
    skus.find(
      (sku) => sku.optionValueIds.length === ids.length && skusMatching([sku], ids).length === 1,
    ) ?? null
  );
}

/**
 * 이 값을 고르면 살 수 있는가. 다른 그룹에서 이미 고른 값과 함께 맞는 SKU 들을 본다.
 * available · soldOut 은 그 통화로 파는 SKU 만으로 정한다(통화 미지정 응답은 모든 SKU 가 해당).
 * - 그 통화로 파는 판매중 SKU 가 하나라도 있으면 available
 * - 그 통화로 파는 품절 SKU 가 있으면 soldOut
 * - 남은 것 중 그 통화로 팔지 않는 SKU 가 판매 종료가 아니면 notSold(기본 통화로는 살 수 있거나 품절인 조합)
 * - 맞는 SKU 가 없거나 판매 종료뿐이면 unavailable
 */
export function optionValueState(
  skus: ProductSku[],
  selection: OptionSelection,
  groupId: string,
  valueId: string,
): OptionValueState {
  const others = Object.entries(selection)
    .filter(([id]) => id !== groupId)
    .map(([, value]) => value);
  const matching = skusMatching(skus, [...others, valueId]);
  const sold = matching.filter(isSoldInCurrency);
  if (sold.some((sku) => sku.saleStatus.code === 'ON_SALE')) return 'available';
  if (sold.some((sku) => sku.saleStatus.code === 'SOLD_OUT')) return 'soldOut';
  if (matching.some(marksNotSold)) return 'notSold';
  return 'unavailable';
}

/** 옵션 그룹 한 줄 요약 — 그룹 이름과 고른 값, 고르기 전이면 지금 살 수 있는 값들 */
export type OptionSummary = { groupId: string; name: string; values: string[]; selected: boolean };

/**
 * 모바일 하단 구매 바에 보일 옵션 요약(#60 — 375px 첫 화면에 사이즈가 보이도록).
 * 고른 그룹은 그 값 하나, 아직 고르지 않은 그룹은 다른 선택과 함께 판매중인 값만 보인다. 살 수 있는 값이 없는 그룹은 뺀다.
 */
export function optionSummary(
  groups: ProductOptionGroup[],
  skus: ProductSku[],
  selection: OptionSelection,
): OptionSummary[] {
  return groups.flatMap((group): OptionSummary[] => {
    const chosen = group.values.find(
      (value) => value.optionValueId === selection[group.optionGroupId],
    );
    if (chosen) {
      return [
        { groupId: group.optionGroupId, name: group.name, values: [chosen.name], selected: true },
      ];
    }
    const values = group.values
      .filter(
        (value) =>
          optionValueState(skus, selection, group.optionGroupId, value.optionValueId) ===
          'available',
      )
      .map((value) => value.name);
    return values.length > 0
      ? [{ groupId: group.optionGroupId, name: group.name, values, selected: false }]
      : [];
  });
}

/** 값 하나를 고른 다음 선택. 새 값과 함께 살 수 없게 된 다른 그룹의 선택은 푼다 */
export function selectOption(
  skus: ProductSku[],
  selection: OptionSelection,
  groupId: string,
  valueId: string,
): OptionSelection {
  const next = { ...selection, [groupId]: valueId };
  for (const [otherGroup, otherValue] of Object.entries(next)) {
    if (otherGroup === groupId) continue;
    if (optionValueState(skus, next, otherGroup, otherValue) !== 'available') {
      delete next[otherGroup];
    }
  }
  return next;
}

export type DisplayPrice = {
  salePrice: Money;
  /** 할인 전 정가 — 상품 표시가에 대한 값이라, SKU 를 골랐으면 그 판매가가 표시가와 같을 때만 */
  listPrice: Money | null;
  discountRate: number | null;
  /** SKU 를 아직 정하지 않았고 옵션에 따라 가격이 올라간다 */
  from: boolean;
};

/**
 * 표시할 가격. SKU 가 정해지면 그 SKU 의 서버 판매가, 아니면 상품 최저가다.
 * 클라이언트는 더하거나 빼지 않는다 — 금액은 모두 서버 값이다.
 * 그 통화로 팔지 않는 SKU(가격 null)는 정하지 않은 것과 같이 상품 가격을 보이고, 범위(`~`) 판정에서도 뺀다 —
 * 다른 통화 값을 섞거나 환산하지 않는다.
 */
export function displayPrice(
  product: Pick<ProductDetail, 'salePrice' | 'listPrice' | 'discountRate' | 'saleStatus' | 'skus'>,
  sku: ProductSku | null,
): DisplayPrice {
  const priced = sku && isSoldInCurrency(sku) ? sku : null;
  if (priced && priced.saleStatus.code !== 'STOP_SELLING') {
    // 정가 · 할인율은 상품의 표시 판매가(최저가)에 대한 값이다. 판매가가 다른 SKU 에 붙이면 틀린 정가가 된다
    const base =
      priced.salePrice.amount === product.salePrice.amount &&
      priced.salePrice.currency === product.salePrice.currency;
    return {
      salePrice: priced.salePrice,
      listPrice: base ? product.listPrice : null,
      discountRate: base ? product.discountRate : null,
      from: false,
    };
  }
  // 재고가 없어 품절인 SKU도 목록의 가격 범위에 들어간다. 상품 자체가 판매 종료면
  // 상세 응답이 개별 SKU의 원래 상태를 가리므로 그 경우의 기존 범위 표시는 유지한다.
  const surcharge =
    !priced &&
    product.skus.some(
      (candidate) =>
        isSoldInCurrency(candidate) &&
        candidate.salePrice.currency === product.salePrice.currency &&
        (product.saleStatus.code === 'STOP_SELLING' ||
          candidate.saleStatus.code !== 'STOP_SELLING') &&
        candidate.salePrice.amount !== product.salePrice.amount,
    );
  return {
    salePrice: product.salePrice,
    listPrice: product.listPrice,
    discountRate: product.discountRate,
    from: surcharge,
  };
}
