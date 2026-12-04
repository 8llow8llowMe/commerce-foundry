import type { PageResponse } from '@cf/api-client';
import { STOCKS_PATH } from './types';

/**
 * 품절 임박 SKU 목록(#225). BE `StockAlertAdminController#getLowStocks` — product-service.
 * `GET /api/v1/admin/stocks/low?page=&size=`(`INVENTORY_READ`). 기준 수량을 정해 둔 SKU 중 판매 가능 수량이 기준 이하인 것만,
 * 수량 → SKU 아이디 오름차순으로 온다. 읽기 전용이다.
 */

export const LOW_STOCK_PATH = `${STOCKS_PATH}/low`;
export const LOW_STOCK_HREF = '/stocks/low';

/** 서버 기본값과 같다(1~100) */
export const LOW_PAGE_SIZE = 20;

/** 판매 상태가 정상인 코드(BE `SaleStatus.ON_SALE`). 이 값이 아니면 상태 칸에 보인다 */
export const NORMAL_SALE_STATUS = 'ON_SALE';

export type LowStockStatus = { code: string; name: string; description: string };

export type LowStockItem = {
  skuId: string;
  productId: string;
  productName: string;
  /** 옵션 값 아이디 조합(옵션 없으면 빈 문자열). 화면에는 보이지 않는다. */
  optionValueKey: string;
  availableQuantity: number;
  thresholdQuantity: number;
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

export function isLowStockItem(value: unknown): value is LowStockItem {
  return (
    isObject(value) &&
    isText(value.skuId) &&
    value.skuId !== '' &&
    isText(value.productId) &&
    value.productId !== '' &&
    isText(value.productName) &&
    isText(value.optionValueKey) &&
    isCount(value.availableQuantity) &&
    isCount(value.thresholdQuantity) &&
    typeof value.productVisible === 'boolean' &&
    isStatus(value.productSaleStatus) &&
    isStatus(value.skuSaleStatus) &&
    isText(value.policyUpdatedAt)
  );
}

/** 응답 → 목록. 모양이 다르면 null(화면은 불러오기 실패로 본다) */
export function parseLowStockList(value: unknown): PageResponse<LowStockItem> | null {
  if (
    !isObject(value) ||
    !Array.isArray(value.contents) ||
    !isCount(value.page) ||
    !isCount(value.size) ||
    !isCount(value.totalElements) ||
    !isCount(value.totalPages) ||
    !value.contents.every(isLowStockItem)
  ) {
    return null;
  }
  return {
    contents: value.contents,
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
