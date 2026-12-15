import type { PageResponse } from '@cf/api-client';
import { STOCKS_PATH } from './types';

/**
 * 품절 임박 SKU 목록(#225). BE `StockAlertAdminController#getLowStocks` — product-service.
 * `GET /api/v1/admin/stocks/low?page=&size=`(`INVENTORY_READ`). 기준 수량을 정해 둔 SKU 중 판매 가능 수량이 **적용 기준** 이하인 것만,
 * 수량 → SKU 아이디 오름차순으로 온다. 기준 자체는 SKU 별 정책 API(`low-policy.ts`)로 정한다.
 * 적용 기준은 판매 속도 기준을 켠 SKU 면 max(고정 기준, 재주문 시점 수량)일 수 있다(#229 B안, `backend/docs/stock-alert-guide.md`).
 */

export const LOW_STOCK_PATH = `${STOCKS_PATH}/low`;
export const LOW_STOCK_HREF = '/stocks/low';

/** 서버 기본값과 같다(1~100) */
export const LOW_PAGE_SIZE = 20;

/** 판매 상태가 정상인 코드(BE `SaleStatus.ON_SALE`). 이 값이 아니면 상태 칸에 보인다 */
export const NORMAL_SALE_STATUS = 'ON_SALE';

/** 기준 출처 코드(BE `thresholdBasis.code`). 화면에는 코드가 아니라 아래 문구를 보인다 */
export const THRESHOLD_BASIS_FIXED = 'FIXED';
export const THRESHOLD_BASIS_SALES_VELOCITY = 'SALES_VELOCITY';

export type LowStockStatus = { code: string; name: string; description: string };

export type LowStockItem = {
  skuId: string;
  productId: string;
  productName: string;
  /** 옵션 값 아이디 조합(옵션 없으면 빈 문자열). 화면에는 보이지 않는다. */
  optionValueKey: string;
  availableQuantity: number;
  /** 적용 기준 — 판매 속도 기준이 반영된 뒤의 값. 정책 폼을 이 값으로 채우지 않는다(고정 기준은 아래 칸) */
  thresholdQuantity: number;
  /** 저장된 고정 기준. 이 칸이 없는 이전 서버 응답이면 `thresholdQuantity` 와 같게 채운다 */
  configuredThresholdQuantity: number;
  /** 판매 속도 기준(재주문 시점 수량). 켜지 않았거나 계산 값이 없으면 null */
  velocityThresholdQuantity: number | null;
  /** 기준 출처. 이전 서버 응답(칸 없음)이면 null — 고정 기준으로 본다 */
  thresholdBasis: LowStockStatus | null;
  productVisible: boolean;
  productSaleStatus: LowStockStatus;
  skuSaleStatus: LowStockStatus;
  policyUpdatedAt: string;
};

// ── 화면 조건(주소가 정본) ─────────────────────────────────────────

export type LowStockQuery = { page: number };
export const DEFAULT_LOW_QUERY: LowStockQuery = { page: 0 };

type SearchParams = Record<string, string | string[] | undefined>;

/** 주소 → 조건. 0 이상 6자리 이하 정수만 받고 나머지는 첫 페이지 */
export function parseLowStockQuery(params: SearchParams): LowStockQuery {
  const raw = params.page;
  const page = Array.isArray(raw) ? raw[0] : raw;
  return { page: page && /^\d{1,6}$/.test(page) ? Number(page) : 0 };
}

export function lowStockHref(query: LowStockQuery): string {
  return query.page > 0 ? `${LOW_STOCK_HREF}?page=${query.page}` : LOW_STOCK_HREF;
}

export function lowStockApiPath(query: LowStockQuery): string {
  return `${LOW_STOCK_PATH}?page=${query.page}&size=${LOW_PAGE_SIZE}`;
}

// ── 응답 검증 ──────────────────────────────────────────────────

const isObject = (value: unknown): value is Record<string, unknown> =>
  value !== null && typeof value === 'object';
const isCount = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
const isText = (value: unknown): value is string => typeof value === 'string';

function isStatus(value: unknown): value is LowStockStatus {
  return (
    isObject(value) &&
    isText(value.code) &&
    value.code !== '' &&
    isText(value.name) &&
    isText(value.description)
  );
}

/**
 * 응답 항목 → 화면 항목. 모양이 다르면 null.
 * FE 와 BE 는 따로 배포되므로 #229 B안 칸(`configuredThresholdQuantity` · `velocityThresholdQuantity` · `thresholdBasis`)이 없는
 * 이전 응답도 받는다 — 고정 기준만 쓰던 때라 고정 기준 = 적용 기준, 판매 속도 기준 없음으로 채운다. 칸이 있으면 모양을 검증한다.
 */
export function parseLowStockItem(value: unknown): LowStockItem | null {
  if (
    !isObject(value) ||
    !isText(value.skuId) ||
    value.skuId === '' ||
    !isText(value.productId) ||
    value.productId === '' ||
    !isText(value.productName) ||
    !isText(value.optionValueKey) ||
    !isCount(value.availableQuantity) ||
    !isCount(value.thresholdQuantity) ||
    typeof value.productVisible !== 'boolean' ||
    !isStatus(value.productSaleStatus) ||
    !isStatus(value.skuSaleStatus) ||
    !isText(value.policyUpdatedAt)
  ) {
    return null;
  }
  const configured = value.configuredThresholdQuantity;
  const velocity = value.velocityThresholdQuantity;
  const basis = value.thresholdBasis;
  if (configured !== undefined && !isCount(configured)) return null;
  if (velocity !== undefined && velocity !== null && !isCount(velocity)) return null;
  if (basis !== undefined && !isStatus(basis)) return null;
  return {
    skuId: value.skuId,
    productId: value.productId,
    productName: value.productName,
    optionValueKey: value.optionValueKey,
    availableQuantity: value.availableQuantity,
    thresholdQuantity: value.thresholdQuantity,
    configuredThresholdQuantity: configured ?? value.thresholdQuantity,
    velocityThresholdQuantity: velocity ?? null,
    thresholdBasis: basis ?? null,
    productVisible: value.productVisible,
    productSaleStatus: value.productSaleStatus,
    skuSaleStatus: value.skuSaleStatus,
    policyUpdatedAt: value.policyUpdatedAt,
  };
}

/** 응답 → 목록. 모양이 다르면 null(화면은 불러오기 실패로 본다) */
export function parseLowStockList(value: unknown): PageResponse<LowStockItem> | null {
  if (
    !isObject(value) ||
    !Array.isArray(value.contents) ||
    !isCount(value.page) ||
    !isCount(value.size) ||
    !isCount(value.totalElements) ||
    !isCount(value.totalPages)
  ) {
    return null;
  }
  const contents: LowStockItem[] = [];
  for (const raw of value.contents) {
    const item = parseLowStockItem(raw);
    if (!item) return null;
    contents.push(item);
  }
  return {
    contents,
    page: value.page,
    size: value.size,
    totalElements: value.totalElements,
    totalPages: value.totalPages,
  };
}

// ── 표시 ───────────────────────────────────────────────────────

/** 상품 숨김 · 판매 상태가 정상이 아닌 것만, 서버 `name` 으로. 모두 정상이면 빈 배열 */
export function lowStockFlags(item: LowStockItem): string[] {
  const flags: string[] = [];
  if (!item.productVisible) flags.push('상품 숨김');
  if (item.productSaleStatus.code !== NORMAL_SALE_STATUS)
    flags.push(`상품 ${item.productSaleStatus.name}`);
  if (item.skuSaleStatus.code !== NORMAL_SALE_STATUS) flags.push(`옵션 ${item.skuSaleStatus.name}`);
  return flags;
}

/** 옵션 값 아이디는 보이지 않고 있고 없고만 알린다 */
export const lowStockOptionLabel = (item: Pick<LowStockItem, 'optionValueKey'>) =>
  item.optionValueKey === '' ? '옵션 없음' : '옵션 SKU';

const count = new Intl.NumberFormat('ko-KR');

/** 판매 속도 기준이 적용 기준일 때의 출처 문구. 내부 코드(`SALES_VELOCITY`)는 보이지 않는다 */
export const SALES_VELOCITY_BASIS_LABEL = '판매 속도로 올린 기준';
export const FIXED_BASIS_LABEL = '직접 정한 기준';

/**
 * 기준 칸의 출처 문구. `label` 은 적용 기준이 어디서 왔는지, `detail` 은 고정 기준이 적용 기준과 다를 때의 보조 문구다.
 * - 판매 속도 → "판매 속도로 올린 기준" + "직접 정한 기준 N개"
 * - 고정 → "직접 정한 기준"
 * - 모르는 코드 → 서버 `name`(비면 출처 문구 없음). 코드 문자열은 어떤 경우에도 보이지 않는다.
 * - 이전 서버 응답(출처 없음) → 출처 문구 없이 수량만
 */
export function lowStockThresholdSource(
  item: Pick<LowStockItem, 'thresholdQuantity' | 'configuredThresholdQuantity' | 'thresholdBasis'>,
): { label: string | null; detail: string | null } {
  const basis = item.thresholdBasis;
  const velocity = basis?.code === THRESHOLD_BASIS_SALES_VELOCITY;
  const label = !basis
    ? null
    : velocity
      ? SALES_VELOCITY_BASIS_LABEL
      : basis.code === THRESHOLD_BASIS_FIXED
        ? FIXED_BASIS_LABEL
        : basis.name.trim() || null;
  const differs = item.configuredThresholdQuantity !== item.thresholdQuantity;
  const detail =
    velocity || differs
      ? `${FIXED_BASIS_LABEL} ${count.format(item.configuredThresholdQuantity)}개`
      : null;
  return { label, detail };
}
