import { addDays, isDateOnly, periodLength, seoulToday, type Period } from '@/lib/analytics/period';

export const SUPPORT_METRICS_API_PATH = '/api/v1/admin/support/metrics';
export const SUPPORT_METRICS_HREF = '/support/conversations/metrics';

const MAX_DAYS = 31;

export const METRICS_PERIOD_ERROR =
  '서울 날짜 기준으로 시작일을 포함하고 종료일을 제외해 1~31일을 선택해 주세요.';

export function defaultMetricsPeriod(now: Date): Period {
  const to = seoulToday(now);
  return { from: addDays(to, -7), to };
}

type MetricsQueryError = 'SUPPORT_124' | 'SUPPORT_198' | 'SUPPORT_199';

export function metricsPeriodError({ from, to }: Period): MetricsQueryError | null {
  if (!from || !to) return 'SUPPORT_199';
  if (!isDateOnly(from) || !isDateOnly(to)) return 'SUPPORT_198';
  const days = periodLength({ from, to }) - 1;
  return from.startsWith('0000') || to.startsWith('0000') || days < 1 || days > MAX_DAYS
    ? 'SUPPORT_124'
    : null;
}

export function metricsQueryError(query: URLSearchParams): MetricsQueryError | null {
  const names = ['from', 'to', 'groupBy'];
  if (names.some((name) => !query.has(name) || query.get(name) === '')) return 'SUPPORT_199';
  if (
    names.some((name) => query.getAll(name).length > 1) ||
    [...query.keys()].some((name) => !names.includes(name)) ||
    query.get('groupBy') !== 'DAY'
  ) {
    return 'SUPPORT_198';
  }
  return metricsPeriodError({ from: query.get('from') ?? '', to: query.get('to') ?? '' });
}

export function metricsApiPath(period: Period): string {
  return `${SUPPORT_METRICS_API_PATH}?${new URLSearchParams({ ...period, groupBy: 'DAY' })}`;
}

export const METRIC_COUNTS = [
  ['receivedCount', '접수'],
  ['handoffRequestedCount', '이관 요청'],
  ['terminalCount', '최초 종료'],
  ['resolvedCount', '해결 종료'],
  ['closedCount', '일반 종료'],
  ['unconfirmedAiClosureCandidateCount', 'AI 미확인 종료 후보'],
] as const;

type CountKey = (typeof METRIC_COUNTS)[number][0];
type StoredDay = Record<CountKey, number> & {
  metricDate: string;
  asOf: string;
  handoffRate: number | null;
};

export type MetricsDay = StoredDay | { metricDate: string; asOf: null };

const uncomputed = [
  'unconfirmedClosureCount',
  'abandonedCount',
  'automaticResolutionRate',
  'recontactRate',
] as const;

function record(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

/** 서버가 제공한 날짜만 쓴다. 빠진 행·집계 값을 0이나 미집계로 추정하지 않는다. */
export function parseMetricsDays(body: unknown, period: Period): MetricsDay[] | null {
  if (
    !record(body) ||
    body.from !== period.from ||
    body.to !== period.to ||
    body.zone !== 'Asia/Seoul' ||
    !Array.isArray(body.days) ||
    body.days.length !== periodLength(period) - 1
  ) {
    return null;
  }

  const days: MetricsDay[] = [];
  for (const [index, day] of (body.days as unknown[]).entries()) {
    const metricDate = addDays(period.from, index);
    if (
      !record(day) ||
      day.metricDate !== metricDate ||
      uncomputed.some((key) => day[key] !== null)
    ) {
      return null;
    }
    if (day.asOf === null) {
      if (day.handoffRate !== null || METRIC_COUNTS.some(([key]) => day[key] !== null)) {
        return null;
      }
      days.push({ metricDate, asOf: null });
      continue;
    }
    if (
      typeof day.asOf !== 'string' ||
      !day.asOf.endsWith('Z') ||
      !Number.isFinite(Date.parse(day.asOf)) ||
      METRIC_COUNTS.some(([key]) => !count(day[key])) ||
      (day.receivedCount === 0
        ? day.handoffRate !== null
        : typeof day.handoffRate !== 'number' ||
          !Number.isFinite(day.handoffRate) ||
          day.handoffRate < 0 ||
          day.handoffRate > 1)
    ) {
      return null;
    }
    days.push(day as StoredDay);
  }
  return days;
}
