import { apiFetch, ApiError } from '@cf/api-client';
import { accessDeniedOf, type AccessDenied } from '@/lib/api-errors';
import { loginCooldownSec } from '@/lib/auth/login-cooldown';
import type { Period } from './period';
import { INVALID_PERIOD_CODE } from './types';

const BASE_PATH = '/api/v1/admin/analytics';
const MAX_BREAKDOWN_ROWS = 20;

export const PAGE_LABELS = {
  HOME: '메인',
  CATEGORY: '카테고리',
  PRODUCT_LIST: '상품 목록',
  PRODUCT_DETAIL: '상품 상세',
  SEARCH: '검색',
  CART: '장바구니',
  CHECKOUT: '주문서',
  ORDER: '주문 내역',
  MYPAGE: '마이페이지',
  CONTENT: '안내 · 콘텐츠',
  OTHER: '기타',
} as const;

type PageCode = keyof typeof PAGE_LABELS;
type PageSummary = {
  page: PageCode;
  views: number;
  visits: number;
  averageDwellSeconds: number | null;
};

export type VisitSummary = {
  pageViews: number;
  visits: number;
  averageDwellSeconds: number | null;
  pages: PageSummary[];
};
export type ReferrerRow = { host: string | null; visits: number };
export type UtmRow = {
  source: string | null;
  medium: string | null;
  campaign: string | null;
  visits: number;
};

type CountryRow = { countryCode: string | null; visits: number };
export type CountryBreakdown = { totalVisits: number; rows: CountryRow[] };

export type BreakdownLoad<T> =
  | { kind: 'ok'; data: T }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'invalidPeriod' }
  | { kind: 'rateLimited'; retryAfterSec: number }
  | { kind: 'unavailable' }
  | { kind: 'failed' };

const MASKED = '가려진 값';
const HOST_LABEL = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
const UTM = /^[a-z0-9._-]{1,50}$/;

const record = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);
const count = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
const dwell = (value: unknown): value is number | null => value === null || count(value);
const pageCode = (value: unknown): value is PageCode =>
  typeof value === 'string' && Object.hasOwn(PAGE_LABELS, value);

// 서버 입력 제한을 표시에도 적용해 기본 집계에 뜻밖의 원문이 섞여도 노출하지 않는다.
function reportLabel(value: unknown, kind: 'host' | 'utm'): string | null {
  if (value === null || value === '*') return value;
  if (
    typeof value !== 'string' ||
    value.length > 253 ||
    /[^a-z0-9._-]/.test(value) ||
    /^[0-9]+(?:\.[0-9]+){3}$/.test(value) ||
    /[0-9]{9,}/.test(value.replace(/[._-]/g, ''))
  ) {
    return MASKED;
  }
  if (kind === 'utm') return UTM.test(value) ? value : MASKED;
  const labels = value.split('.');
  return !/^[0-9]+$/.test(labels.at(-1) ?? '') && labels.every((label) => HOST_LABEL.test(label))
    ? value
    : MASKED;
}

export function normalizeSummary(value: unknown): VisitSummary | null {
  if (!record(value)) return null;
  const { pageViews, visits, averageDwellSeconds, pages } = value;
  if (
    !count(pageViews) ||
    !count(visits) ||
    !dwell(averageDwellSeconds) ||
    !Array.isArray(pages) ||
    pages.length > Object.keys(PAGE_LABELS).length
  )
    return null;
  const rows: PageSummary[] = [];
  for (const item of pages as unknown[]) {
    if (!record(item)) return null;
    const { page, views, visits: pageVisits, averageDwellSeconds: pageDwell } = item;
    if (
      !record(page) ||
      !pageCode(page.code) ||
      !count(views) ||
      !count(pageVisits) ||
      !dwell(pageDwell) ||
      rows.some((row) => row.page === page.code)
    )
      return null;
    rows.push({ page: page.code, views, visits: pageVisits, averageDwellSeconds: pageDwell });
  }
  return { pageViews, visits, averageDwellSeconds, pages: rows };
}

function normalizeRows<T>(
  value: unknown,
  mapRow: (row: Record<string, unknown>, visits: number) => T,
): T[] | null {
  if (!Array.isArray(value) || value.length > MAX_BREAKDOWN_ROWS) return null;
  const rows: T[] = [];
  for (const item of value as unknown[]) {
    if (!record(item) || !count(item.visits)) return null;
    rows.push(mapRow(item, item.visits));
  }
  return rows;
}

function normalizeCountries(value: unknown): CountryBreakdown | null {
  if (!record(value)) return null;
  const { totalVisits, rows: rawRows } = value;
  if (!count(totalVisits) || !Array.isArray(rawRows)) return null;

  const codes = new Set<string | null>();
  const rows: CountryRow[] = [];
  let remainingVisits = totalVisits;
  for (const item of rawRows as unknown[]) {
    if (!record(item)) return null;
    const { countryCode, visits } = item;
    if (
      countryCode !== null &&
      (typeof countryCode !== 'string' ||
        countryCode.length !== 2 ||
        !/^[A-Z]{2}$/.test(countryCode))
    )
      return null;
    if (!count(visits) || visits === 0 || visits > remainingVisits || codes.has(countryCode))
      return null;

    codes.add(countryCode);
    remainingVisits -= visits;
    rows.push({ countryCode, visits });
  }
  return remainingVisits === 0 ? { totalVisits, rows } : null;
}

async function load<T>(
  endpoint: 'summary' | 'referrers' | 'utm' | 'countries',
  period: Period,
  normalize: (value: unknown) => T | null,
  signal: AbortSignal,
): Promise<BreakdownLoad<T>> {
  const params = new URLSearchParams({ from: period.from, to: period.to });
  try {
    const data = normalize(
      await apiFetch<unknown>(`${BASE_PATH}/${endpoint}?${params}`, {
        method: 'GET',
        cache: 'no-store',
        signal,
      }),
    );
    return data === null ? { kind: 'failed' } : { kind: 'ok', data };
  } catch (cause) {
    if (signal.aborted) throw cause;
    const denied = accessDeniedOf(cause);
    if (denied) return { kind: 'denied', denied };
    if (cause instanceof ApiError) {
      if (endpoint === 'countries' && cause.status === 404) {
        return cause.kind === 'notFound' && cause.code === 'COMMON_001'
          ? { kind: 'unavailable' }
          : { kind: 'failed' };
      }
      if (
        cause.code === INVALID_PERIOD_CODE &&
        (endpoint !== 'countries' || cause.status === 400)
      ) {
        return { kind: 'invalidPeriod' };
      }
    }
    const retryAfterSec = loginCooldownSec(cause);
    return retryAfterSec > 0 ? { kind: 'rateLimited', retryAfterSec } : { kind: 'failed' };
  }
}

export function loadVisitSummary(
  period: Period,
  signal: AbortSignal,
): Promise<BreakdownLoad<VisitSummary>> {
  return load('summary', period, normalizeSummary, signal);
}

export function loadReferrers(
  period: Period,
  signal: AbortSignal,
): Promise<BreakdownLoad<ReferrerRow[]>> {
  return load(
    'referrers',
    period,
    (value) =>
      normalizeRows(value, (row, visits) => ({
        host: reportLabel(row.host, 'host'),
        visits,
      })),
    signal,
  );
}

export function loadUtm(period: Period, signal: AbortSignal): Promise<BreakdownLoad<UtmRow[]>> {
  return load(
    'utm',
    period,
    (value) =>
      normalizeRows(value, (row, visits) => ({
        source: reportLabel(row.source, 'utm'),
        medium: reportLabel(row.medium, 'utm'),
        campaign: reportLabel(row.campaign, 'utm'),
        visits,
      })),
    signal,
  );
}

export function loadCountries(
  period: Period,
  signal: AbortSignal,
): Promise<BreakdownLoad<CountryBreakdown>> {
  return load('countries', period, normalizeCountries, signal);
}
