const API_PATH = '/api/v1/admin/reports/sales';
const PAGE_SIZE = 20;
// The persistence query binds the page offset as a signed Java int.
const MAX_PAGE_INDEX = Math.floor(2_147_483_647 / PAGE_SIZE);
export const SALES_REPORTS_HREF = '/reports/sales';

export const PERIOD_LABELS = { DAILY: '일간', WEEKLY: '주간', MONTHLY: '월간' } as const;
export type PeriodType = keyof typeof PERIOD_LABELS;
export type ReportQuery = { periodType: PeriodType | null; page: number };

export function isPeriodType(value: unknown): value is PeriodType {
  return typeof value === 'string' && Object.hasOwn(PERIOD_LABELS, value);
}

export function parseReportQuery(
  params: Record<string, string | string[] | undefined>,
): ReportQuery {
  const { periodType, page } = params;
  const pageIndex = typeof page === 'string' && /^\d{1,10}$/.test(page) ? Number(page) : 0;
  return {
    periodType: isPeriodType(periodType) ? periodType : null,
    page: pageIndex <= MAX_PAGE_INDEX ? pageIndex : 0,
  };
}

function queryParams({ periodType }: ReportQuery): URLSearchParams {
  const params = new URLSearchParams();
  if (periodType) params.set('periodType', periodType);
  return params;
}

export function reportsApiPath(query: ReportQuery): string {
  const params = queryParams(query);
  params.set('page', String(query.page));
  params.set('size', String(PAGE_SIZE));
  return `${API_PATH}?${params}`;
}

export function reportsHref(query: ReportQuery): string {
  const params = queryParams(query);
  if (query.page > 0) params.set('page', String(query.page));
  return params.size ? `${SALES_REPORTS_HREF}?${params}` : SALES_REPORTS_HREF;
}

export function isReportId(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^[1-9]\d{0,18}$/.test(value) &&
    BigInt(value) <= 9_223_372_036_854_775_807n
  );
}

export function reportHref(id: string): string {
  return `${SALES_REPORTS_HREF}/${encodeURIComponent(id)}`;
}

export function reportApiPath(id: string): string {
  return `${API_PATH}/${encodeURIComponent(id)}`;
}
