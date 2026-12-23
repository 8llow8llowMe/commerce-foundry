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

/**
 * AI 응답 실패율(#472). 원장 사실이라 상담 스냅숏(`asOf`)과 무관하게 날마다 온다.
 * 계약 위반은 응답 전체를 버리지 않고 이 칸만 `UNAVAILABLE`(조회 불가)로 격리한다.
 */
export type AiResponseRate =
  /** `NOT_PROVIDED` 는 서버 상태가 아니라 칸 자체가 없는 응답(해당 BE 배포 전)이다 */
  | { status: 'DAY_OPEN' | 'UNAVAILABLE' | 'NOT_PROVIDED' }
  | {
      status: 'NO_ELIGIBLE_CALLS' | 'OBSERVED';
      failureCount: number;
      eligibleCallCount: number;
      /** NO_ELIGIBLE_CALLS 면 null(미산출). 0 으로 바꾸지 않는다 */
      failureRate: number | null;
      pendingCount: number;
      notSentCount: number;
      abandonedCount: number;
      /** 정산 대기(pendingCount > 0)가 남아 다음 조회에서 바뀔 수 있다 */
      provisional: boolean;
      observedAt: string;
    };

/**
 * 재문의율(#472). `INVALID` 는 서버 상태가 아니라 화면이 계약 위반을 격리한 값이다(확인 불가).
 * `NOT_PROVIDED` 는 칸 자체가 없는 응답(해당 BE 배포 전)이다.
 */
export type RecontactRate =
  | { status: 'DISABLED' | 'INVALID' | 'NOT_PROVIDED' }
  | { status: 'OBSERVING'; observationDays: number }
  | {
      status: 'NO_ELIGIBLE_TERMINALS' | 'OBSERVED';
      observationDays: number;
      eligibleTerminalCount: number;
      recontactedCount: number;
      /** NO_ELIGIBLE_TERMINALS 면 null(미산출) */
      rate: number | null;
      /** 관측 창을 덮지 못해 분모에서 뺀 비회원 종료 수. BE 가 아직 주지 않으면 null */
      excludedGuestTerminalCount: number | null;
    };

/**
 * AI 자동 해결률(#1783). 고객이 해결을 확인한 대화만 분자에 든다(하한).
 * `INVALID` · `NOT_PROVIDED` 는 재문의율과 같이 서버 상태가 아니라 화면이 붙인 값이다.
 */
export type AutomaticResolutionRate =
  | { status: 'DISABLED' | 'INVALID' | 'NOT_PROVIDED' }
  | { status: 'BEFORE_EVIDENCE' | 'OBSERVING'; observationDays: number }
  | {
      status: 'NO_ELIGIBLE_TERMINALS' | 'OBSERVED';
      observationDays: number;
      maturedTerminalCount: number;
      confirmedResolutionCount: number;
      /** NO_ELIGIBLE_TERMINALS 면 null(미산출) */
      rate: number | null;
    };

export type MetricsDay = (StoredDay | { metricDate: string; asOf: null }) & {
  aiUsage: AiUsage;
  aiResponse: AiResponseRate;
  recontact: RecontactRate;
  automaticResolution: AutomaticResolutionRate;
};

/** 근거 데이터가 없어 계속 미산출인 칸. 값이 오면 계약이 바뀐 것이라 응답을 받지 않는다 */
const uncomputed = ['unconfirmedClosureCount', 'abandonedCount'] as const;

function record(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function ratio(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 && value <= 1;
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

const AI_RESPONSE_COUNTS = [
  'failureCount',
  'eligibleCallCount',
  'pendingCount',
  'notSentCount',
  'abandonedCount',
] as const;

export function parseAiResponse(value: unknown): AiResponseRate {
  const unavailable = { status: 'UNAVAILABLE' } as const;
  if (value === undefined) return { status: 'NOT_PROVIDED' };
  if (!record(value)) return unavailable;
  const { status } = value;
  if (status === 'DAY_OPEN' || status === 'UNAVAILABLE') {
    const rest = [...AI_RESPONSE_COUNTS, 'failureRate', 'provisional', 'observedAt'] as const;
    return rest.every((key) => value[key] === null) ? { status } : unavailable;
  }
  if (status !== 'NO_ELIGIBLE_CALLS' && status !== 'OBSERVED') return unavailable;
  if (
    AI_RESPONSE_COUNTS.some((key) => !count(value[key])) ||
    !utcInstant(value.observedAt) ||
    value.provisional !== (value.pendingCount as number) > 0
  ) {
    return unavailable;
  }
  const failureCount = value.failureCount as number;
  const eligibleCallCount = value.eligibleCallCount as number;
  const valid =
    status === 'NO_ELIGIBLE_CALLS'
      ? eligibleCallCount === 0 && failureCount === 0 && value.failureRate === null
      : eligibleCallCount > 0 && failureCount <= eligibleCallCount && ratio(value.failureRate);
  if (!valid) return unavailable;
  return {
    status,
    failureCount,
    eligibleCallCount,
    failureRate: value.failureRate as number | null,
    pendingCount: value.pendingCount as number,
    notSentCount: value.notSentCount as number,
    abandonedCount: value.abandonedCount as number,
    provisional: value.provisional as boolean,
    observedAt: value.observedAt as string,
  };
}

const RECONTACT_COUNTS = ['eligibleTerminalCount', 'recontactedCount'] as const;

/**
 * `recontactRate`(기존 칸)는 OBSERVED 일 때만 `rate` 와 같고 그 밖에는 null 이어야 한다.
 * 범위를 벗어난 값도 응답 전체가 아니라 이 칸만 확인 불가로 격리한다.
 */
export function parseRecontact(value: unknown, recontactRate: unknown): RecontactRate {
  const invalid = { status: 'INVALID' } as const;
  if (recontactRate !== null && !ratio(recontactRate)) return invalid;
  if (value === undefined) return recontactRate === null ? { status: 'NOT_PROVIDED' } : invalid;
  if (!record(value)) return invalid;
  const { status, observationDays, rate } = value;
  // 나중에 더해진 칸이라 없어도(undefined) 받는다
  const excluded = value.excludedGuestTerminalCount ?? null;
  if ((status === 'DISABLED' || status === 'OBSERVING') && excluded !== null) return invalid;
  if (excluded !== null && !count(excluded)) return invalid;
  if (status === 'DISABLED') {
    return observationDays === null &&
      rate === null &&
      RECONTACT_COUNTS.every((key) => value[key] === null) &&
      recontactRate === null
      ? { status }
      : invalid;
  }
  if (!count(observationDays) || observationDays === 0) return invalid;
  if (status === 'OBSERVING') {
    return rate === null &&
      RECONTACT_COUNTS.every((key) => value[key] === null) &&
      recontactRate === null
      ? { status, observationDays }
      : invalid;
  }
  if (status !== 'NO_ELIGIBLE_TERMINALS' && status !== 'OBSERVED') return invalid;
  const { eligibleTerminalCount, recontactedCount } = value;
  if (!count(eligibleTerminalCount) || !count(recontactedCount)) return invalid;
  const valid =
    status === 'NO_ELIGIBLE_TERMINALS'
      ? eligibleTerminalCount === 0 &&
        recontactedCount === 0 &&
        rate === null &&
        recontactRate === null
      : eligibleTerminalCount > 0 &&
        recontactedCount <= eligibleTerminalCount &&
        ratio(rate) &&
        recontactRate === rate;
  if (!valid) return invalid;
  return {
    status,
    observationDays,
    eligibleTerminalCount,
    recontactedCount,
    rate: rate as number | null,
    excludedGuestTerminalCount: excluded,
  };
}

const AUTOMATIC_RESOLUTION_COUNTS = ['maturedTerminalCount', 'confirmedResolutionCount'] as const;

/** `automaticResolutionRate`(기존 칸)와의 관계와 격리 방식은 `parseRecontact` 와 같다. */
export function parseAutomaticResolution(
  value: unknown,
  automaticResolutionRate: unknown,
): AutomaticResolutionRate {
  const invalid = { status: 'INVALID' } as const;
  if (automaticResolutionRate !== null && !ratio(automaticResolutionRate)) return invalid;
  if (value === undefined) {
    return automaticResolutionRate === null ? { status: 'NOT_PROVIDED' } : invalid;
  }
  if (!record(value)) return invalid;
  const { status, observationDays, rate } = value;
  const unobserved =
    rate === null &&
    AUTOMATIC_RESOLUTION_COUNTS.every((key) => value[key] === null) &&
    automaticResolutionRate === null;
  if (status === 'DISABLED') return unobserved && observationDays === null ? { status } : invalid;
  if (!count(observationDays) || observationDays === 0) return invalid;
  if (status === 'BEFORE_EVIDENCE' || status === 'OBSERVING') {
    return unobserved ? { status, observationDays } : invalid;
  }
  if (status !== 'NO_ELIGIBLE_TERMINALS' && status !== 'OBSERVED') return invalid;
  const { maturedTerminalCount, confirmedResolutionCount } = value;
  if (!count(maturedTerminalCount) || !count(confirmedResolutionCount)) return invalid;
  const valid =
    status === 'NO_ELIGIBLE_TERMINALS'
      ? maturedTerminalCount === 0 &&
        confirmedResolutionCount === 0 &&
        rate === null &&
        automaticResolutionRate === null
      : maturedTerminalCount > 0 &&
        confirmedResolutionCount <= maturedTerminalCount &&
        ratio(rate) &&
        automaticResolutionRate === rate;
  if (!valid) return invalid;
  return {
    status,
    observationDays,
    maturedTerminalCount,
    confirmedResolutionCount,
    rate: rate as number | null,
  };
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
    // 스냅숏과 무관한 원장 · 관측 칸. 스냅숏이 없는 날에도 붙인다.
    const quality = {
      aiResponse: parseAiResponse(day.aiResponse),
      recontact: parseRecontact(day.recontact, day.recontactRate),
      automaticResolution: parseAutomaticResolution(
        day.automaticResolution,
        day.automaticResolutionRate,
      ),
    };
    if (day.asOf === null) {
      if (day.handoffRate !== null || METRIC_COUNTS.some(([key]) => day[key] !== null)) {
        return null;
      }
      days.push({ metricDate, asOf: null, aiUsage: parseAiUsage(day.aiUsage, false), ...quality });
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
      ...quality,
    });
  }
  return days;
}

const qualityPercent = new Intl.NumberFormat('ko-KR', {
  style: 'percent',
  minimumFractionDigits: 1,
  maximumFractionDigits: 2,
});
const qualityNumber = new Intl.NumberFormat('ko-KR');

/** 품질 비율(0~1). null 은 0% 가 아니라 미산출이다 */
export function formatQualityRate(rate: number | null): string {
  return rate === null ? '미산출' : qualityPercent.format(rate);
}

/** 표 한 칸: 대표 값과 그 아래 보조 줄 */
export type MetricCell = { value: string; notes: string[] };

export function aiResponseCell(aiResponse: AiResponseRate): MetricCell {
  switch (aiResponse.status) {
    case 'DAY_OPEN':
      return { value: '당일 집계 전', notes: [] };
    case 'UNAVAILABLE':
      return { value: '조회 불가', notes: [] };
    case 'NOT_PROVIDED':
      return { value: '미제공', notes: [] };
    default: {
      const notes = [
        `실패 ${qualityNumber.format(aiResponse.failureCount)} / 대상 ${qualityNumber.format(aiResponse.eligibleCallCount)}`,
      ];
      if (aiResponse.provisional) {
        notes.push(`잠정 (대기 ${qualityNumber.format(aiResponse.pendingCount)}건)`);
      }
      return { value: formatQualityRate(aiResponse.failureRate), notes };
    }
  }
}

const MEMBER_BASIS_DAYS = 7;

export function recontactCell(recontact: RecontactRate): MetricCell {
  switch (recontact.status) {
    case 'DISABLED':
      return { value: '미산출', notes: ['관측 꺼짐'] };
    case 'INVALID':
      return { value: '확인 불가', notes: [] };
    case 'NOT_PROVIDED':
      return { value: '미제공', notes: [] };
    case 'OBSERVING':
      return { value: `관측 중(${qualityNumber.format(recontact.observationDays)}일)`, notes: [] };
    default:
      return {
        value: formatQualityRate(recontact.rate),
        notes: [
          // 관측 창(N일)을 덮지 못한 비회원 종료는 분모에서 빠진다. 기본 7일 이상이면 비회원이 모두 빠진다.
          recontact.observationDays >= MEMBER_BASIS_DAYS ? '회원 기준' : '비회원 일부 포함',
          `재문의 ${qualityNumber.format(recontact.recontactedCount)} / 종료 ${qualityNumber.format(recontact.eligibleTerminalCount)}`,
          ...(recontact.excludedGuestTerminalCount
            ? [`비회원 제외 ${qualityNumber.format(recontact.excludedGuestTerminalCount)}건`]
            : []),
        ],
      };
  }
}

/** 0%(고객 확인 없음) · 종료 없음 · 관측 중을 서로 다른 문구로 보인다 */
export function automaticResolutionCell(resolution: AutomaticResolutionRate): MetricCell {
  switch (resolution.status) {
    case 'DISABLED':
      return { value: '미산출', notes: ['관측 꺼짐'] };
    case 'INVALID':
      return { value: '확인 불가', notes: [] };
    case 'NOT_PROVIDED':
      return { value: '미산출', notes: [] };
    case 'BEFORE_EVIDENCE':
      return { value: '미산출', notes: ['고객 확인 기록 전'] };
    case 'OBSERVING':
      return { value: `관측 중(${qualityNumber.format(resolution.observationDays)}일)`, notes: [] };
    case 'NO_ELIGIBLE_TERMINALS':
      return { value: '미산출', notes: ['종료 없음'] };
    default:
      return {
        value: formatQualityRate(resolution.rate),
        notes: [
          `고객 확인 ${qualityNumber.format(resolution.confirmedResolutionCount)} / 종료 ${qualityNumber.format(resolution.maturedTerminalCount)}`,
        ],
      };
  }
}
