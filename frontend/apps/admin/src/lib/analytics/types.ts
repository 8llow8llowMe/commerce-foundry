import type { Period } from './period';

/**
 * 어드민 방문 분석 API(BE #226, 계약 정본 `backend/docs/visit-analytics.md` "#227 소비 계약").
 * 두 API 모두 한국 날짜 기준 양 끝 포함 · 최대 31일이고, ADMIN · OWNER 만 부를 수 있다(`REPORT_READ` + 역할).
 */
export const ADMIN_ANALYTICS_PRODUCTS_PATH = '/api/v1/admin/analytics/products';

/** `GET .../top` 한 줄 — 최대 20개, 조회수 내림차순 · 상품 아이디 오름차순 */
export type TopProduct = { productId: string; views: number };

/** `GET .../{productId}/daily` 한 줄 — 날짜 오름차순, 조회수 0 인 날은 빠져 있다 */
export type DailyViews = { day: string; views: number };

const periodParams = (period: Period) =>
  new URLSearchParams({ from: period.from, to: period.to }).toString();

export function topProductsPath(period: Period): string {
  return `${ADMIN_ANALYTICS_PRODUCTS_PATH}/top?${periodParams(period)}`;
}

export function dailyProductPath(productId: string, period: Period): string {
  return `${ADMIN_ANALYTICS_PRODUCTS_PATH}/${encodeURIComponent(productId)}/daily?${periodParams(period)}`;
}

/** 잘못된 기간 */
export const INVALID_PERIOD_CODE = 'VISIT_ANALYTICS_101';
/** 잘못된 상품 */
export const INVALID_PRODUCT_CODE = 'VISIT_ANALYTICS_102';
