import { apiFetch, ApiError } from '@cf/api-client';
import { accessDeniedOf, type AccessDenied } from '@/lib/api-errors';
import { isLongId } from '@/lib/product/query';
import { isDateOnly, type Period } from './period';
import {
  dailyProductPath,
  INVALID_PERIOD_CODE,
  INVALID_PRODUCT_CODE,
  topProductsPath,
  type DailyViews,
  type TopProduct,
} from './types';

export type AnalyticsLoad<T> =
  | { kind: 'ok'; rows: T[] }
  | { kind: 'denied'; denied: AccessDenied }
  /** 400 `VISIT_ANALYTICS_101` — 기간을 다시 고르라고 안내한다 */
  | { kind: 'invalidPeriod' }
  /** 400 `VISIT_ANALYTICS_102` — 그 상품의 추이를 볼 수 없다 */
  | { kind: 'invalidProduct' }
  /** 그 밖(연결 · 5xx · 모양이 다른 응답) — "다시 불러오기" */
  | { kind: 'failed' };

/** 양의 64비트 정수 문자열(BE 상품 아이디) */
export function isProductId(value: unknown): value is string {
  return typeof value === 'string' && isLongId(value);
}

const isCount = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;

/** 순위 응답을 계약 모양으로. 배열이 아니면 null(실패), 모양이 틀린 줄 · 같은 상품의 두 번째 줄은 뺀다 */
export function normalizeTopProducts(data: unknown): TopProduct[] | null {
  if (!Array.isArray(data)) return null;
  const seen = new Set<string>();
  const rows: TopProduct[] = [];
  for (const item of data as unknown[]) {
    if (typeof item !== 'object' || item === null) continue;
    const { productId, views } = item as Record<string, unknown>;
    if (!isProductId(productId) || !isCount(views) || seen.has(productId)) continue;
    seen.add(productId);
    rows.push({ productId, views });
  }
  return rows;
}

/** 일별 응답을 계약 모양으로. 배열이 아니면 null(실패), 모양이 틀린 줄은 뺀다 */
export function normalizeDailyViews(data: unknown): DailyViews[] | null {
  if (!Array.isArray(data)) return null;
  const rows: DailyViews[] = [];
  for (const item of data as unknown[]) {
    if (typeof item !== 'object' || item === null) continue;
    const { day, views } = item as Record<string, unknown>;
    if (isDateOnly(day) && isCount(views)) rows.push({ day, views });
  }
  return rows;
}

async function load<T>(
  path: string,
  normalize: (data: unknown) => T[] | null,
  signal?: AbortSignal,
): Promise<AnalyticsLoad<T>> {
  try {
    const rows = normalize(await apiFetch<unknown>(path, { signal }));
    return rows ? { kind: 'ok', rows } : { kind: 'failed' };
  } catch (cause) {
    if (signal?.aborted) throw cause;
    const denied = accessDeniedOf(cause);
    if (denied) return { kind: 'denied', denied };
    if (cause instanceof ApiError && cause.code === INVALID_PERIOD_CODE) {
      return { kind: 'invalidPeriod' };
    }
    if (cause instanceof ApiError && cause.code === INVALID_PRODUCT_CODE) {
      return { kind: 'invalidProduct' };
    }
    return { kind: 'failed' };
  }
}

/**
 * 기간의 상품 조회수 순위(최대 20개). 401 · 403 은 상태(`AccessNotice`), 400 기간 오류는 기간 안내, 그 밖은 "다시 불러오기" 다.
 * 서버 문구는 보이지 않는다. 취소(기간을 바꿈 · 화면 이탈)는 그대로 던진다.
 */
export function loadTopProducts(
  period: Period,
  signal?: AbortSignal,
): Promise<AnalyticsLoad<TopProduct>> {
  return load(topProductsPath(period), normalizeTopProducts, signal);
}

/** 한 상품의 일별 조회수(0 인 날은 빠져 있다 — 채우기는 `fillDailyViews`). 오류 분류는 `loadTopProducts` 와 같다 */
export function loadDailyViews(
  productId: string,
  period: Period,
  signal?: AbortSignal,
): Promise<AnalyticsLoad<DailyViews>> {
  return load(dailyProductPath(productId, period), normalizeDailyViews, signal);
}
