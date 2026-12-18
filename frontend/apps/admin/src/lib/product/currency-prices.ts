import {
  ApiError,
  apiFetch,
  currencyFractionDigits,
  moneyToDecimalString,
  parseMoneyInput,
} from '@cf/api-client';
import { accessDeniedOf, type AccessDenied, type FormErrors } from '@/lib/api-errors';
import { AMOUNT_MAX, CHECK_FIELDS, LIST_PRICE_NOT_HIGHER, PRICE_REQUIRED } from './create';
import { skuOptionLabels, STOP_SELLING, type AdminProductDetail } from './detail';
import { addError, isProductGone, productCurrencyPricesPath } from './section';

// 상품 추가 통화 가격(#20 B2) — `GET` · `PATCH /api/v1/admin/products/{productId}/currency-prices`.
// 계약 정본은 `backend/docs/api-design-guide.md` "상품 추가 통화 가격" 과 `backend/docs/usd-pricing-guide.md` §2-2 · §7-2.
// - 기준통화(어드민 상세의 가격 통화)는 이 API 로 고치지 않는다. 편집할 통화는 응답의 `editableCurrencies` 로 정한다(하드코딩하지 않는다).
// - PATCH 는 병합이다: 통화 · SKU 키가 없으면 보존, null 이면 삭제(통화 null 은 그 통화 전체), 0 은 실제 0. 화면은 바뀐 것만 싣는다.
//   단 판매가 · 정가는 한 쌍 전체 교체라 통화를 실으면 둘 다 싣는다(정가를 빼면 지워진다).
// - 금액은 통화의 최소 단위 정수다. 칸 글자를 `parseMoneyInput` 으로 글자 그대로 옮긴다(부동소수 계산 없음).
// - 유효한 PATCH 는 같은 값이어도 상품 버전을 1 올린다 → 같은 화면의 다른 폼은 응답 `version` 을 써야 한다(`ProductOptionsEditor`).
// - 기능 플래그가 꺼지면 GET · PATCH 모두 409 `PRODUCT_PRICE_001` 이다 — 화면은 오류가 아니라 섹션을 숨긴다.

/** 금액(최소 단위 정수). 통화는 서버 코드 그대로라 `Currency`(KRW · USD) 밖일 수 있다 */
export type CurrencyAmount = { amount: number; currency: string };

export type CurrencySkuPrice = {
  skuId: string;
  /** 이 통화로 팔도록 등록됐다. false 면 `additionalPrice` 는 null(실제 0 과 다르다) */
  registered: boolean;
  additionalPrice: CurrencyAmount | null;
};

export type CurrencyPrice = {
  currency: string;
  salePrice: CurrencyAmount;
  listPrice: CurrencyAmount | null;
  /** 판매 중지 · 은퇴를 포함한 전체 SKU(아이디 오름차순) */
  skus: CurrencySkuPrice[];
};

/** `ProductCurrencyPricesAdminResponse` — GET · PATCH 공통 */
export type CurrencyPrices = {
  productId: string;
  version: number;
  baseCurrency: string;
  editableCurrencies: string[];
  /** 가격이 등록된 추가 통화만 */
  currencyPrices: CurrencyPrice[];
};

/** 기능 꺼짐 — 섹션을 숨긴다 */
export const CURRENCY_PRICE_DISABLED = 'PRODUCT_PRICE_001';

const CURRENCY_CODE = /^[A-Z]{3}$/;

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null;
const isAmount = (value: unknown): value is CurrencyAmount =>
  isRecord(value) &&
  Number.isSafeInteger(value.amount) &&
  typeof value.currency === 'string' &&
  CURRENCY_CODE.test(value.currency);
const isSkuPrice = (value: unknown): value is CurrencySkuPrice =>
  isRecord(value) &&
  typeof value.skuId === 'string' &&
  typeof value.registered === 'boolean' &&
  (value.additionalPrice === null || isAmount(value.additionalPrice));
const isCurrencyPrice = (value: unknown): value is CurrencyPrice =>
  isRecord(value) &&
  typeof value.currency === 'string' &&
  CURRENCY_CODE.test(value.currency) &&
  isAmount(value.salePrice) &&
  (value.listPrice === null || isAmount(value.listPrice)) &&
  Array.isArray(value.skus) &&
  value.skus.every(isSkuPrice);

/** 응답 모양 확인. 통화 코드는 `Intl` 에 넘기므로 세 글자 대문자만 받는다 */
export function isCurrencyPrices(value: unknown): value is CurrencyPrices {
  return (
    isRecord(value) &&
    typeof value.productId === 'string' &&
    Number.isSafeInteger(value.version) &&
    typeof value.baseCurrency === 'string' &&
    Array.isArray(value.editableCurrencies) &&
    value.editableCurrencies.every(
      (code) => typeof code === 'string' && CURRENCY_CODE.test(code),
    ) &&
    Array.isArray(value.currencyPrices) &&
    value.currencyPrices.every(isCurrencyPrice)
  );
}

export type CurrencyPricesLoad =
  | { kind: 'ok'; prices: CurrencyPrices }
  /** 기능 꺼짐(409 `PRODUCT_PRICE_001`) — 섹션을 숨긴다 */
  | { kind: 'disabled' }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'gone' }
  | { kind: 'failed' };

/** 조회 실패 → 화면 상태. 꺼짐은 오류가 아니다 */
export function currencyPricesLoadFailure(
  cause: unknown,
): Exclude<CurrencyPricesLoad, { kind: 'ok' }> {
  const denied = accessDeniedOf(cause);
  if (denied) return { kind: 'denied', denied };
  if (cause instanceof ApiError && cause.code === CURRENCY_PRICE_DISABLED)
    return { kind: 'disabled' };
  if (isProductGone(cause)) return { kind: 'gone' };
  return { kind: 'failed' };
}

type Fetcher = <T>(path: string) => Promise<T>;

/** 추가 통화 가격 조회. 취소(abort)는 그대로 던진다 */
export async function loadCurrencyPrices(
  productId: string,
  fetcher: Fetcher = apiFetch,
): Promise<CurrencyPricesLoad> {
  try {
    const prices = await fetcher<unknown>(productCurrencyPricesPath(productId));
    return isCurrencyPrices(prices) ? { kind: 'ok', prices } : { kind: 'failed' };
  } catch (cause) {
    if (!(cause instanceof ApiError)) throw cause;
    return currencyPricesLoadFailure(cause);
  }
}

// ---------- 금액 글자 ↔ 최소 단위 ----------

/** 최소 단위 정수 → 입력 칸 글자(USD 1237 → '12.37', KRW 3000 → '3000'). `moneyToDecimalString` 이 글자로만 자릿수를 나눈다 */
const decimalOf = (amount: number, currency: string) => moneyToDecimalString({ amount, currency });

/** 칸 단위 안내 — 'USD, 소수 2자리까지' · 'KRW, 정수' */
export function currencyUnitLabel(currency: string): string {
  const digits = currencyFractionDigits(currency);
  return digits === 0 ? `${currency}, 정수` : `${currency}, 소수 ${digits}자리까지`;
}

const groupWhole = (decimal: string) => {
  const [whole = '0', fraction] = decimal.split('.');
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return fraction === undefined ? grouped : `${grouped}.${fraction}`;
};

export const currencyAmountFormat = (currency: string) =>
  currencyFractionDigits(currency) === 0
    ? `${currency} 금액은 0 이상의 정수로 입력해 주세요.`
    : `${currency} 금액은 0 이상, 소수 ${currencyFractionDigits(currency)}자리까지 입력해 주세요. 예를 들어 ${decimalOf(1250, currency)} 을 입력합니다.`;

export const currencyAmountTooLarge = (currency: string) =>
  `${currency} 금액은 ${groupWhole(decimalOf(AMOUNT_MAX, currency))} 이하로 입력해 주세요.`;

export type ParsedAmount =
  { ok: true; amount: number } | { ok: false; message: string } | { ok: null };

/**
 * 칸 글자 → 최소 단위 정수. 빈 칸은 `{ ok: null }`(SKU 칸은 "이 통화로 팔지 않음"), 0 은 실제 0 이다.
 * 음수 · 통화 자릿수보다 긴 소수 · 숫자가 아닌 글자 · 상한(최소 단위 1억) 초과는 막는다 — 서버에 보내지 않는다.
 */
export function parseCurrencyAmount(text: string, currency: string): ParsedAmount {
  const amount = parseMoneyInput(text, currency);
  if (amount === null) return { ok: null };
  if (Number.isNaN(amount)) return { ok: false, message: currencyAmountFormat(currency) };
  if (amount > AMOUNT_MAX) return { ok: false, message: currencyAmountTooLarge(currency) };
  return { ok: true, amount };
}

// ---------- 폼 ----------

export type CurrencySkuRow = {
  skuId: string;
  /** "색상: 쪽빛 · 사이즈: M" */
  label: string;
  retired: boolean;
  /** 판매 상태 이름(서버 `name`) */
  saleStatusName: string;
  onSale: boolean;
};

export type CurrencyForm = {
  currency: string;
  /** 가격이 저장된 통화 */
  saved: boolean;
  /** 칸을 연다 — 저장된 통화는 늘 열려 있고, 새 통화는 "가격 등록" 을 눌러 연다 */
  open: boolean;
  salePrice: string;
  listPrice: string;
  /** SKU 아이디 → 추가금 글자. 빈 칸은 이 통화로 팔지 않음 */
  skus: Record<string, string>;
};

/** 표 줄 — 어드민 상세의 SKU 순서 · 이름 · 판매 상태를 쓴다(아이디 원문은 보이지 않는다, #305) */
export function currencySkuRowsOf(product: AdminProductDetail): CurrencySkuRow[] {
  const labels = skuOptionLabels(product);
  return product.skus.map((sku) => ({
    skuId: sku.skuId,
    label: labels.get(sku.skuId)?.text ?? '',
    retired: labels.get(sku.skuId)?.retired ?? false,
    saleStatusName: sku.saleStatus.name,
    onSale: sku.saleStatus.code !== STOP_SELLING,
  }));
}

const savedOf = (prices: CurrencyPrices, currency: string) =>
  prices.currencyPrices.find((entry) => entry.currency === currency) ?? null;

const savedSkuAmount = (saved: CurrencyPrice | null, skuId: string): number | null => {
  const sku = saved?.skus.find((item) => item.skuId === skuId);
  return sku?.registered && sku.additionalPrice ? sku.additionalPrice.amount : null;
};

/** 응답 → 폼. 통화 순서는 `editableCurrencies` 다 */
export function currencyFormsOf(prices: CurrencyPrices, rows: CurrencySkuRow[]): CurrencyForm[] {
  return prices.editableCurrencies.map((currency) => {
    const saved = savedOf(prices, currency);
    const skus: Record<string, string> = {};
    for (const row of rows) {
      const amount = savedSkuAmount(saved, row.skuId);
      skus[row.skuId] = amount === null ? '' : decimalOf(amount, currency);
    }
    return {
      currency,
      saved: saved !== null,
      open: saved !== null,
      salePrice: saved ? decimalOf(saved.salePrice.amount, currency) : '',
      listPrice: saved?.listPrice ? decimalOf(saved.listPrice.amount, currency) : '',
      skus,
    };
  });
}

/** 글자로 고친 것이 있나 — 같은 화면의 다른 폼을 잠그는 기준이다(금액이 같아도 글자가 바뀌면 고치는 중) */
export function currencyFormsDirty(forms: CurrencyForm[], initial: CurrencyForm[]): boolean {
  const body = (items: CurrencyForm[]) =>
    JSON.stringify(
      items.map((form) => [
        form.currency,
        form.open,
        form.salePrice.trim(),
        form.listPrice.trim(),
        Object.keys(form.skus)
          .sort()
          .map((skuId) => [skuId, (form.skus[skuId] ?? '').trim()]),
      ]),
    );
  return body(forms) !== body(initial);
}

// ---------- PATCH 본문 ----------

export type CurrencyPricePatch = {
  salePrice: number;
  listPrice: number | null;
  /** 바뀐 SKU 만. null 은 이 통화로 팔지 않음(행 삭제) */
  skuAdditionalAmounts?: Record<string, number | null>;
};

export type CurrencyPricesPatch = {
  version: number;
  /** 통화 → 가격. null 은 그 통화 전체 삭제 */
  currencyPrices: Record<string, CurrencyPricePatch | null>;
};

/** 칸 오류 키 — `currencyPrices.USD.salePrice` · `currencyPrices.USD.sku.401` · 표 전체 `currencyPrices.USD.skus` */
export const currencyFieldKey = (currency: string, field: string) =>
  `currencyPrices.${currency}.${field}`;

export const NO_SUPPORTED_SKU =
  '이 통화로 팔 SKU 가 없습니다. 추가금 칸을 하나 이상 채워 주세요(0 도 됩니다). 이 통화로 팔지 않으려면 "판매 안 함"(새 통화는 "등록 취소")을 누릅니다.';
export const CURRENCY_ZERO_REQUIRED =
  '판매중이고 이 통화로 파는 SKU 중 하나는 추가금이 0 이어야 합니다. 판매가가 그 통화의 가장 낮은 가격입니다.';
export const CURRENCY_NOTHING_CHANGED = '바뀐 내용이 없습니다.';

export type BuildCurrencyPrices =
  { ok: true; request: CurrencyPricesPatch | null } | { ok: false; errors: FormErrors };

/**
 * 폼 → PATCH 본문. 바뀐 것만 싣는다 — 바뀌지 않은 통화 · SKU 는 키를 빼 서버가 보존한다.
 * 판매가 · 정가 쌍이나 SKU 하나라도 바뀐 통화만 싣고, 실을 때는 판매가 · 정가를 둘 다 싣는다(정가 생략 = 정가 삭제라서).
 * 새로 연 통화는 채운 SKU 를 모두 싣는다. 바뀐 것이 없으면 `request: null` 이다.
 * 미리 보는 규칙(판정은 서버): 판매가 필수, 정가 > 판매가, 그 통화로 파는 SKU 하나 이상(`PRODUCT_PRICE_004`),
 * 판매중이고 그 통화로 파는 SKU 가 있으면 그중 하나는 추가금 0(`PRODUCT_PRICE_005`). 금액은 비교만 하고 계산하지 않는다.
 */
export function currencyPricesPatch(
  forms: CurrencyForm[],
  prices: CurrencyPrices,
  rows: CurrencySkuRow[],
  version: number,
): BuildCurrencyPrices {
  const errors: FormErrors = {};
  const body: Record<string, CurrencyPricePatch> = {};

  for (const form of forms) {
    if (!form.open) continue;
    const { currency } = form;
    const at = (field: string) => currencyFieldKey(currency, field);
    const saved = savedOf(prices, currency);
    const before = Object.keys(errors).length;

    const sale = parseCurrencyAmount(form.salePrice, currency);
    if (sale.ok === false) addError(errors, at('salePrice'), sale.message);
    const list = parseCurrencyAmount(form.listPrice, currency);
    if (list.ok === false) addError(errors, at('listPrice'), list.message);
    const amounts = rows.map((row) => {
      const parsed = parseCurrencyAmount(form.skus[row.skuId] ?? '', currency);
      if (parsed.ok === false) addError(errors, at(`sku.${row.skuId}`), parsed.message);
      return { row, amount: parsed.ok ? parsed.amount : null };
    });
    if (Object.keys(errors).length > before) continue;

    const saleAmount = sale.ok ? sale.amount : null;
    const listAmount = list.ok ? list.amount : null;
    const skuChanges: Record<string, number | null> = {};
    for (const { row, amount } of amounts) {
      if (saved === null) {
        if (amount !== null) skuChanges[row.skuId] = amount;
      } else if (amount !== savedSkuAmount(saved, row.skuId)) {
        skuChanges[row.skuId] = amount;
      }
    }
    const pairChanged =
      saved === null ||
      saleAmount !== saved.salePrice.amount ||
      listAmount !== (saved.listPrice?.amount ?? null);
    if (!pairChanged && Object.keys(skuChanges).length === 0) continue;

    if (saleAmount === null) addError(errors, at('salePrice'), PRICE_REQUIRED);
    if (saleAmount !== null && listAmount !== null && listAmount <= saleAmount) {
      addError(errors, at('listPrice'), LIST_PRICE_NOT_HIGHER);
    }
    // 저장 뒤 모습 — 표에 없는 SKU(그사이 바뀐 목록)는 서버가 보존하므로 저장된 값으로 본다
    const supported = amounts.filter(({ amount }) => amount !== null);
    const unlisted = (saved?.skus ?? []).filter(
      (sku) => sku.registered && !rows.some((row) => row.skuId === sku.skuId),
    );
    if (supported.length === 0 && unlisted.length === 0) {
      addError(errors, at('skus'), NO_SUPPORTED_SKU);
    }
    const onSale = supported.filter(({ row }) => row.onSale);
    if (onSale.length > 0 && !onSale.some(({ amount }) => amount === 0)) {
      addError(errors, at('skus'), CURRENCY_ZERO_REQUIRED);
    }
    if (saleAmount === null) continue;
    body[currency] = {
      salePrice: saleAmount,
      listPrice: listAmount,
      ...(Object.keys(skuChanges).length > 0 ? { skuAdditionalAmounts: skuChanges } : {}),
    };
  }

  if (Object.keys(errors).length > 0) return { ok: false, errors };
  if (Object.keys(body).length === 0) return { ok: true, request: null };
  return { ok: true, request: { version, currencyPrices: body } };
}

/** 통화 전체 삭제("판매 안 함") 본문 — 그 통화의 상품 가격과 SKU 추가금을 모두 지운다 */
export function removeCurrencyPatch(currency: string, version: number): CurrencyPricesPatch {
  return { version, currencyPrices: { [currency]: null } };
}

// ---------- 저장 · 판매 안 함을 막는 이유 ----------

/**
 * 폼 전체를 막는 이유. 상세의 `version` 이 비었으면(이관 · 시드) 서버가 받지 않으니 `versionMissing` 이 먼저다 —
 * 이때 "최신 내용 불러오기" 를 내면 다시 읽어도 계속 비어 끝없이 읽게 된다. 그다음 상세와 통화 가격을 다른 버전에서 읽었으면 `stale`.
 */
export type CurrencyPanelBlock = 'versionMissing' | 'stale' | null;

export function currencyPanelBlock(
  productVersion: number | null,
  pricesVersion: number,
): CurrencyPanelBlock {
  if (productVersion === null) return 'versionMissing';
  return productVersion === pricesVersion ? null : 'stale';
}

/** 저장 줄 상태 — `SectionForm` 의 `unchanged` · `blocked`. 고친 것이 있어도 막는 이유가 있으면 누를 수 없다 */
export function currencySaveState({
  dirty,
  preview,
  block,
}: {
  dirty: boolean;
  preview: BuildCurrencyPrices;
  block: CurrencyPanelBlock;
}): { unchanged: boolean; blocked: boolean } {
  return { unchanged: !dirty || (preview.ok && preview.request === null), blocked: block !== null };
}

export const currencySaveAllowed = (state: { unchanged: boolean; blocked: boolean }) =>
  !state.unchanged && !state.blocked;

/** "판매 안 함" 을 누를 수 없는 이유 — 버튼 아래에 이유별 안내를 둔다 */
export type CurrencyRemoveBlock = 'dirty' | 'saving' | 'stale' | 'versionMissing' | null;

export function currencyRemoveBlock({
  dirty,
  busy,
  block,
}: {
  dirty: boolean;
  busy: boolean;
  block: CurrencyPanelBlock;
}): CurrencyRemoveBlock {
  if (busy) return 'saving';
  if (block !== null) return block;
  return dirty ? 'dirty' : null;
}

export const CURRENCY_REMOVE_BLOCK_TEXT: Record<Exclude<CurrencyRemoveBlock, null>, string> = {
  dirty: '고친 내용을 저장하거나 되돌린 뒤 끌 수 있습니다.',
  saving: '저장하는 중입니다. 끝난 뒤 끌 수 있습니다.',
  stale: '최신 내용을 불러온 뒤 끌 수 있습니다.',
  versionMissing: '수정 기준 버전이 없어 이 화면에서 끌 수 없습니다.',
};

/** 버전 어긋남 안내 — 쓰기 권한이 없으면 저장 이야기를 빼고 다시 읽기만 권한다 */
export const CURRENCY_STALE_READ_ONLY =
  '그사이 다른 곳에서 이 상품이 바뀌었습니다. 최신 내용을 불러와 확인해 주세요.';

/**
 * 저장 실패 코드 → 문구. 칸 검증(`PRODUCT_PRICE_101~105`)은 미리 막으므로 서버 경로를 칸에 붙이지 않고 폼 전체에 둔다.
 * `PRODUCT_PRICE_002`(기준통화) · `005`(가격 규칙)는 서버 문구가 운영자 문구라 그대로 둔다.
 */
export const CURRENCY_PRICES_VALIDATION: Record<string, string> = {
  PRODUCT_PRICE_001:
    '추가 통화 가격 편집이 꺼져 있습니다. 입력한 값은 저장되지 않았습니다. 화면을 새로 고친 뒤 확인해 주세요.',
  PRODUCT_PRICE_003: 'SKU 목록이 바뀌었습니다. 최신 내용을 불러온 뒤 다시 고쳐 주세요.',
  PRODUCT_PRICE_004: NO_SUPPORTED_SKU,
  PRODUCT_PRICE_101: CURRENCY_NOTHING_CHANGED,
  PRODUCT_PRICE_102: '판매가를 확인해 주세요. 0 이상, 최소 단위 1억 이하입니다.',
  PRODUCT_PRICE_103: '정가를 확인해 주세요. 0 이상, 최소 단위 1억 이하입니다.',
  PRODUCT_PRICE_104: 'SKU 목록을 확인해 주세요(한 번에 최대 100개).',
  PRODUCT_PRICE_105: 'SKU 추가금을 확인해 주세요. 0 이상, 최소 단위 1억 이하입니다.',
  PRODUCT_100: CHECK_FIELDS,
};

/** 문구와 함께 "최신 내용 불러오기" 를 낼 코드 */
export const CURRENCY_PRICES_RELOAD_CODES: ReadonlySet<string> = new Set(['PRODUCT_PRICE_003']);
