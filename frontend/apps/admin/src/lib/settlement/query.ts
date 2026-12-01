import { addDays, isDateOnly, periodLength, seoulToday } from '@/lib/analytics/period';

export const SETTLEMENT_HREF = '/settlements';
const API = '/api/v1/admin/settlements';
const PAGE_SIZE = 20;
export const MAX_MISMATCH_PAGE = Math.floor(2_147_483_647 / PAGE_SIZE);

export const MISMATCH_STATUSES = { OPEN: '미해결', RESOLVED: '해결' } as const;
export const MISMATCH_TYPES = {
  AMOUNT: '승인 금액 불일치',
  STATUS: '상태 불일치',
  MISSING_IN_PG: 'PG 누락',
  MISSING_IN_LEDGER: '결제 기록 누락',
  CANCEL_TOTAL: '취소 금액 불일치',
} as const;

export type SettlementQuery = {
  from: string;
  to: string;
  status: string;
  type: string;
  page: number;
};

export function parseSettlementQuery(
  params: Record<string, string | string[] | undefined>,
  now: Date,
): { query: SettlementQuery; latestDate: string } {
  const latestDate = addDays(seoulToday(now), -1);
  const firstVisit = params.from === undefined && params.to === undefined;
  const from = firstVisit ? addDays(latestDate, -6) : dateField(params.from);
  const to = firstVisit ? latestDate : dateField(params.to);
  const page =
    typeof params.page === 'string' && /^\d{1,10}$/.test(params.page) ? Number(params.page) : 0;
  return {
    latestDate,
    query: {
      from,
      to,
      status: optionField(params.status, MISMATCH_STATUSES),
      type: optionField(params.type, MISMATCH_TYPES),
      page: page <= MAX_MISMATCH_PAGE ? page : 0,
    },
  };
}

function dateField(value: unknown): string {
  return isDateOnly(value) && !value.startsWith('0000-') ? value : '';
}

function optionField(value: unknown, options: Record<string, string>): string {
  return typeof value === 'string' && Object.hasOwn(options, value) ? value : '';
}

export function settlementPeriodError(query: SettlementQuery, latestDate: string): string | null {
  if (!dateField(query.from) || !dateField(query.to))
    return '시작일과 종료일을 모두 확인해 주세요.';
  if (query.from > query.to) return '시작일은 종료일 이전이거나 같은 날이어야 합니다.';
  if (query.to > latestDate) return '한국 시간 기준 어제까지 조회할 수 있습니다.';
  if (periodLength(query) > 92) return '양 끝을 포함해 최대 92일까지 조회할 수 있습니다.';
  return null;
}

function periodParams({ from, to }: SettlementQuery): URLSearchParams {
  return new URLSearchParams({ from, to });
}

function mismatchParams(query: SettlementQuery) {
  const params = periodParams(query);
  if (query.status) params.set('status', query.status);
  if (query.type) params.set('type', query.type);
  params.set('page', String(query.page));
  return params;
}

export function settlementHref(query: SettlementQuery): string {
  return `${SETTLEMENT_HREF}?${mismatchParams(query)}`;
}

export function settlementDaysPath(query: SettlementQuery): string {
  return `${API}?${periodParams(query)}`;
}

export function settlementMismatchesPath(query: SettlementQuery): string {
  const params = mismatchParams(query);
  params.set('size', String(PAGE_SIZE));
  return `${API}/mismatches?${params}`;
}
