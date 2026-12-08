import { describe, expect, it } from 'vitest';
import { isSettlementDays, readPayoutSchedule, type SettlementDay } from './model';

const day: SettlementDay = {
  soldDate: '2026-11-29',
  status: { code: 'FAILED', name: '실행 실패' },
  itemCount: 4,
  pgAmountTotal: { amount: 10, currency: 'KRW' },
  feeTotal: { amount: 1, currency: 'KRW' },
  payOutTotal: { amount: 9, currency: 'KRW' },
  mismatchCount: 0,
  collectedAt: '2026-11-29T16:30:00.123456789Z',
  reconciledAt: null,
};
const schedule = {
  dates: ['2026-12-01', '2026-12-07'],
  undatedItemCount: 1,
  source: 'TOSS_SETTLEMENT',
  observedAt: day.collectedAt,
};

describe('지급 예정일 관측 근거', () => {
  it.each([
    { itemCount: 4, dates: schedule.dates, undatedItemCount: 1 },
    { itemCount: 2, dates: [], undatedItemCount: 2 },
    { itemCount: 0, dates: [], undatedItemCount: 0 },
    { itemCount: 1, dates: ['2028-02-29'], undatedItemCount: 0 },
  ])('거래 수와 날짜의 종류가 일관된 마지막 수집 자료를 받는다 (%o)', (counts) => {
    const { itemCount, dates, undatedItemCount } = counts;
    expect(
      readPayoutSchedule({
        ...day,
        itemCount,
        payoutSchedule: { ...schedule, dates, undatedItemCount },
      }),
    ).toEqual({ kind: 'observed', dates, undatedItemCount });
  });

  it('첫 수집 성공 기록 없음, 명시적 null, 이전 응답의 필드 누락을 구분한다', () => {
    expect(readPayoutSchedule({ ...day, collectedAt: null, payoutSchedule: null })).toEqual({
      kind: 'uncollected',
    });
    expect(readPayoutSchedule({ ...day, payoutSchedule: null })).toEqual({ kind: 'countMismatch' });
    expect(readPayoutSchedule(day)).toEqual({ kind: 'unavailable' });
  });

  it.each([
    ['배열로 온 근거', []],
    ['알 수 없는 출처', { ...schedule, source: 'OTHER' }],
    ['다른 수집 시각', { ...schedule, observedAt: '2026-11-29T16:30:01Z' }],
    ['같은 시각의 다른 원문', { ...schedule, observedAt: '2026-11-29T16:30:00.123456789+00:00' }],
    ['배열이 아닌 날짜 목록', { ...schedule, dates: '2026-12-01' }],
    ['없는 날짜', { ...schedule, dates: ['2026-02-29'] }],
    ['UTC 일시가 섞인 날짜 목록', { ...schedule, dates: ['2026-12-07T00:00:00Z'] }],
    ['내림차순 날짜', { ...schedule, dates: ['2026-12-07', '2026-12-01'] }],
    ['중복 날짜', { ...schedule, dates: ['2026-12-01', '2026-12-01'] }],
    ['음수 건수', { ...schedule, undatedItemCount: -1 }],
    ['소수 건수', { ...schedule, undatedItemCount: 1.5 }],
    ['부정확한 정수 건수', { ...schedule, undatedItemCount: Number.MAX_SAFE_INTEGER + 1 }],
    ['거래 수보다 많은 미기록 건수', { ...schedule, dates: [], undatedItemCount: 5 }],
    ['날짜 있는 거래 수보다 많은 날짜', { ...schedule, undatedItemCount: 3 }],
    ['날짜 있는 거래가 있는데 빈 목록', { ...schedule, dates: [] }],
  ])('일별 요약을 유지하고 잘못된 예정일 근거만 숨긴다 (%s)', (_, payoutSchedule) => {
    const row = { ...day, payoutSchedule };
    expect(isSettlementDays([row])).toBe(true);
    expect(readPayoutSchedule(row)).toEqual({ kind: 'unavailable' });
  });

  it.each(['2026-02-30T16:30:00Z', '2026-11-29T24:00:00Z', '2026-11-29T16:30:00+00:00'])(
    '기존 요약이 허용해도 올바른 UTC 일시가 아니면 근거를 숨긴다 (%s)',
    (collectedAt) => {
      const row = { ...day, collectedAt, payoutSchedule: { ...schedule, observedAt: collectedAt } };
      expect(isSettlementDays([row])).toBe(true);
      expect(readPayoutSchedule(row)).toEqual({ kind: 'unavailable' });
      expect(readPayoutSchedule({ ...row, payoutSchedule: null })).toEqual({ kind: 'unavailable' });
    },
  );
});
