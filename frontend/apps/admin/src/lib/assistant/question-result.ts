import type { Currency, Money } from '@cf/api-client';
import { formatAdminMoney } from '@/lib/admin-money';
import { isPeriodType, isReportId, PERIOD_LABELS, type PeriodType } from '@/lib/sales-report/query';
import { isReportDate } from '@/lib/sales-report/report';

export const JOB_STATUS_LABELS = {
  QUEUED: '대기',
  RUNNING: '실행 중',
  RETRY_WAITING: '재시도 대기',
  SUCCEEDED: '완료',
  FAILED: '실패',
  CANCELLED: '취소',
  LEASE_EXPIRED: '실행 시간 만료',
  UNAVAILABLE: '확인 불가',
} as const;

type JobStatus = keyof typeof JOB_STATUS_LABELS;
type JobState = {
  status: { code: JobStatus };
  retryScheduledAt: string | null;
};
type Day = { date: string; netSales: Money };
type Evidence = {
  status: { code: 'AVAILABLE' | 'PARTIAL' | 'UNVERIFIED' };
  generatedAt: string | null;
  dailyNetSales: Day[];
  periodNetSales: Money | null;
};
type Source = JobState & {
  periodType: { code: PeriodType };
  startDate: string;
  endDate: string;
  zone: string;
  currency: Currency;
  evidence: Evidence | null;
};
export type QuestionResult = JobState & { source: Source | null };

export function questionResultHref(questionId: string): string {
  return '/assistant/questions/' + encodeURIComponent(questionId);
}

export function questionResultApiPath(questionId: string): string {
  return '/api/v1/admin' + questionResultHref(questionId);
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isInstant(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value) &&
    isReportDate(value.slice(0, 10)) &&
    Number.isFinite(Date.parse(value))
  );
}

function isJobState(value: Record<string, unknown>): value is Record<string, unknown> & JobState {
  const { status, retryScheduledAt } = value;
  return (
    isRecord(status) &&
    typeof status.code === 'string' &&
    Object.hasOwn(JOB_STATUS_LABELS, status.code) &&
    (retryScheduledAt === null || (status.code === 'RETRY_WAITING' && isInstant(retryScheduledAt)))
  );
}

function isAmount(value: unknown, currency: Currency): value is Money {
  return (
    isRecord(value) &&
    value.currency === currency &&
    typeof value.amount === 'number' &&
    Number.isSafeInteger(value.amount) &&
    value.amount >= 0
  );
}

function isEvidence(
  value: unknown,
  currency: Currency,
  startDate: string,
  endDate: string,
): value is Evidence {
  if (!isRecord(value) || !isRecord(value.status) || !Array.isArray(value.dailyNetSales))
    return false;
  const { status, reportId, generatedAt, dailyNetSales, periodNetSales } = value;
  if (status.code === 'UNVERIFIED') {
    return (
      reportId === null &&
      generatedAt === null &&
      dailyNetSales.length === 0 &&
      periodNetSales === null
    );
  }
  if (
    !isReportId(reportId) ||
    !isInstant(generatedAt) ||
    dailyNetSales.length === 0 ||
    !(status.code === 'AVAILABLE'
      ? isAmount(periodNetSales, currency)
      : status.code === 'PARTIAL' && periodNetSales === null)
  )
    return false;

  // Dates are inclusive store-calendar dates. Count the labels in UTC without a DST adjustment.
  const dayCount = (Date.parse(endDate) - Date.parse(startDate)) / 86_400_000 + 1;
  if (
    status.code === 'AVAILABLE'
      ? dailyNetSales.length !== dayCount
      : dailyNetSales.length >= dayCount
  ) {
    return false;
  }

  let previousDate = '';
  for (const day of dailyNetSales) {
    if (
      !isRecord(day) ||
      !isReportDate(day.date) ||
      day.date < startDate ||
      day.date > endDate ||
      day.date <= previousDate ||
      !isAmount(day.netSales, currency)
    )
      return false;
    previousDate = day.date;
  }
  return true;
}

function isSource(value: unknown): value is Source {
  if (!isRecord(value) || !isJobState(value)) return false;
  const { currency, jobId, periodType, startDate, endDate, zone, evidence } = value;
  return (
    isReportId(jobId) &&
    isRecord(periodType) &&
    isPeriodType(periodType.code) &&
    isReportDate(startDate) &&
    isReportDate(endDate) &&
    startDate <= endDate &&
    typeof zone === 'string' &&
    zone.trim().length > 0 &&
    (currency === 'KRW' || currency === 'USD') &&
    (value.status.code === 'SUCCEEDED'
      ? isEvidence(evidence, currency, startDate, endDate)
      : evidence === null)
  );
}

export function readQuestionResult(value: unknown, questionId: string): QuestionResult | null {
  if (
    !isRecord(value) ||
    value.questionId !== questionId ||
    !isJobState(value) ||
    value.status.code === 'UNAVAILABLE'
  )
    return null;
  const { source } = value;
  if (source === null || (value.status.code === 'SUCCEEDED' && isSource(source))) {
    return { status: value.status, retryScheduledAt: value.retryScheduledAt, source };
  }
  return null;
}

/**
 * 근거가 있는 답 문장. 질문이 끝났고(SUCCEEDED) 저장 근거가 AVAILABLE · PARTIAL 이며 서버가 기간 합계를 줬을 때만 만든다.
 * 금액은 서버 `periodNetSales` 를 포맷만 한다 — 일별 값을 더하지 않는다. 그 밖(UNVERIFIED · 원천 없음 · 진행 중 · 합계 null)은 null 이다.
 * 지금 계약에서 PARTIAL 의 합계는 늘 null 이라(`readQuestionResult` 가 다른 값을 거절한다) PARTIAL 꼬리말은 계약이 바뀔 때를 위한 것이다.
 */
export function questionAnswerOf(result: QuestionResult | null): string | null {
  if (result?.status.code !== 'SUCCEEDED') return null;
  const source = result.source;
  const evidence = source?.evidence;
  if (!source || !evidence || evidence.periodNetSales === null) return null;
  const evidenceStatus = evidence.status.code;
  if (evidenceStatus !== 'AVAILABLE' && evidenceStatus !== 'PARTIAL') return null;
  const answer =
    `${PERIOD_LABELS[source.periodType.code]} ${source.startDate} ~ ${source.endDate} ` +
    `${source.currency} 순매출은 ${formatAdminMoney(evidence.periodNetSales)}입니다.`;
  return evidenceStatus === 'PARTIAL' ? `${answer} 근거가 확인된 날짜만 합친 값입니다.` : answer;
}
