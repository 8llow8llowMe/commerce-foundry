import type { Money, PageResponse } from '@cf/api-client';
import { isDateOnly } from '@/lib/analytics/period';

type Metadata = { code: string; name: string };

export type SettlementDay = {
  soldDate: string;
  status: Metadata;
  itemCount: number;
  pgAmountTotal: Money;
  feeTotal: Money;
  payOutTotal: Money;
  mismatchCount: number;
  collectedAt: string | null;
  reconciledAt: string | null;
  payoutSchedule?: unknown;
};

type PayoutScheduleEvidence =
  | { kind: 'uncollected' }
  | { kind: 'countMismatch' }
  | { kind: 'unavailable' }
  | { kind: 'observed'; dates: string[]; undatedItemCount: number };

export type SettlementMismatch = {
  mismatchId: string;
  soldDate: string;
  paymentKey: string | null;
  paymentId: string | null;
  type: Metadata;
  status: Metadata;
  resolution: Metadata | null;
  expected: Money;
  actual: Money;
  detectedAt: string;
  resolvedAt: string | null;
  resolutionNote: string | null;
};

function record(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function metadata(value: unknown): value is Metadata {
  return record(value) && typeof value.code === 'string' && typeof value.name === 'string';
}

function money(value: unknown): value is Money {
  return (
    record(value) &&
    Number.isSafeInteger(value.amount) &&
    (value.currency === 'KRW' || value.currency === 'USD')
  );
}

function instant(value: unknown): value is string {
  return typeof value === 'string' && Number.isFinite(Date.parse(value));
}

function identifier(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9]\d{0,18}$/.test(value);
}

function day(value: unknown): value is SettlementDay {
  return (
    record(value) &&
    isDateOnly(value.soldDate) &&
    metadata(value.status) &&
    count(value.itemCount) &&
    count(value.mismatchCount) &&
    money(value.pgAmountTotal) &&
    value.pgAmountTotal.currency === 'KRW' &&
    money(value.feeTotal) &&
    value.feeTotal.currency === 'KRW' &&
    money(value.payOutTotal) &&
    value.payOutTotal.currency === 'KRW' &&
    (value.collectedAt === null || instant(value.collectedAt)) &&
    (value.reconciledAt === null || instant(value.reconciledAt))
  );
}

function mismatch(value: unknown): value is SettlementMismatch {
  return (
    record(value) &&
    identifier(value.mismatchId) &&
    isDateOnly(value.soldDate) &&
    (value.paymentKey === null ||
      (typeof value.paymentKey === 'string' && /^(?:.{8})?\*\*\*$/.test(value.paymentKey))) &&
    (value.paymentId === null || identifier(value.paymentId)) &&
    metadata(value.type) &&
    metadata(value.status) &&
    (value.resolution === null || metadata(value.resolution)) &&
    money(value.expected) &&
    money(value.actual) &&
    instant(value.detectedAt) &&
    (value.resolvedAt === null || instant(value.resolvedAt)) &&
    (value.resolutionNote === null || typeof value.resolutionNote === 'string')
  );
}

/** 불일치 한 건 — 목록 항목과 직접 해소 응답(닫힌 뒤의 항목)이 같은 모양이다 */
export function isSettlementMismatch(value: unknown): value is SettlementMismatch {
  return mismatch(value);
}

export function isSettlementDays(value: unknown): value is SettlementDay[] {
  return Array.isArray(value) && value.every(day);
}

function isOrderedDateList(value: unknown): value is string[] {
  if (!Array.isArray(value)) return false;
  let previous = '';
  for (const date of value) {
    if (!isDateOnly(date) || date <= previous) return false;
    previous = date;
  }
  return true;
}

const UTC_INSTANT = /^\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z$/;

/** 예정일 근거만 좁힌다. 이전 응답이나 손상된 근거가 있어도 일별 요약은 표시한다. */
export function readPayoutSchedule({
  collectedAt,
  itemCount,
  payoutSchedule,
}: SettlementDay): PayoutScheduleEvidence {
  if (collectedAt === null) return { kind: 'uncollected' };
  if (!UTC_INSTANT.test(collectedAt) || !isDateOnly(collectedAt.slice(0, 10))) {
    return { kind: 'unavailable' };
  }
  if (payoutSchedule === null) return { kind: 'countMismatch' };
  if (!record(payoutSchedule)) return { kind: 'unavailable' };

  const { dates, undatedItemCount, source, observedAt } = payoutSchedule;
  if (
    source !== 'TOSS_SETTLEMENT' ||
    observedAt !== collectedAt ||
    !count(undatedItemCount) ||
    undatedItemCount > itemCount ||
    !isOrderedDateList(dates)
  ) {
    return { kind: 'unavailable' };
  }

  const datedItemCount = itemCount - undatedItemCount;
  if (dates.length > datedItemCount || (dates.length === 0 && datedItemCount > 0)) {
    return { kind: 'unavailable' };
  }
  return { kind: 'observed', dates, undatedItemCount };
}

export function isMismatchPage(value: unknown): value is PageResponse<SettlementMismatch> {
  return (
    record(value) &&
    Array.isArray(value.contents) &&
    value.contents.every(mismatch) &&
    count(value.page) &&
    count(value.size) &&
    value.size > 0 &&
    count(value.totalElements) &&
    count(value.totalPages)
  );
}
