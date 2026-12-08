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
export const AI_COST_AMOUNTS = [
  ['settledCostMicros', '정산액'],
  ['measuredCostMicros', '실측 정산액'],
  ['estimatedSettledCostMicros', '추정 정산액'],
  ['pendingEstimateMicros', '미정산 예약액'],
] as const;

type CostKey = (typeof AI_COST_AMOUNTS)[number][0];
type AiCostGroup = Record<CostKey, number | null> & {
  model: string;
  provider: string | null;
};

type AiUsage =
  | { status: 'NOT_AGGREGATED' | 'UNAVAILABLE' }
  | { status: 'UNOBSERVED'; capturedAt: string | null }
  | { status: 'OBSERVED'; capturedAt: string | null; groups: AiCostGroup[] };

type StoredDay = Record<CountKey, number> & {
  metricDate: string;
  asOf: string;
  handoffRate: number | null;
  partial: boolean;
};

export type MetricsDay = (StoredDay | { metricDate: string; asOf: null }) & { aiUsage: AiUsage };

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

function utcInstant(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z$/.test(value) &&
    isDateOnly(value.slice(0, 10))
  );
}

function parseAiUsage(value: unknown, hasSnapshot: boolean): AiUsage {
  const unavailable = { status: 'UNAVAILABLE' } as const;
  if (!record(value)) return unavailable;
  const { status, capturedAt, groups } = value;
  if (!hasSnapshot) {
    return status === 'NOT_AGGREGATED' && capturedAt === null && groups === null
      ? { status }
      : unavailable;
  }
  if ((capturedAt !== null && !utcInstant(capturedAt)) || !Array.isArray(groups)) {
    return unavailable;
  }
  if (status === 'UNOBSERVED' && groups.length === 0) return { status, capturedAt };
  if (status !== 'OBSERVED' || groups.length === 0) return unavailable;

  const parsed: AiCostGroup[] = [];
  const keys = new Set<string>();
  for (const group of groups as unknown[]) {
    if (
      !record(group) ||
      group.feature !== 'support-faq' ||
      group.costCurrency !== 'USD' ||
      typeof group.model !== 'string' ||
      group.model.trim() === '' ||
      (group.provider !== null && typeof group.provider !== 'string') ||
      AI_COST_AMOUNTS.some(([key]) => group[key] !== null && !count(group[key])) ||
      (group.settledCostMicros === null && group.pendingEstimateMicros === null)
    ) {
      return unavailable;
    }
    const key = JSON.stringify([group.provider, group.model]);
    if (keys.has(key)) return unavailable;
    keys.add(key);
    parsed.push(group as AiCostGroup);
  }
  return { status, capturedAt, groups: parsed };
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
      days.push({ metricDate, asOf: null, aiUsage: parseAiUsage(day.aiUsage, false) });
      continue;
    }
    if (
      !utcInstant(day.asOf) ||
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
    const asOfInSeoul = seoulToday(new Date(day.asOf));
    days.push({
      ...(day as Omit<StoredDay, 'partial'>),
      partial: Number(asOfInSeoul.replaceAll('-', '')) <= Number(metricDate.replaceAll('-', '')),
      aiUsage: parseAiUsage(day.aiUsage, true),
    });
  }
  return days;
}
