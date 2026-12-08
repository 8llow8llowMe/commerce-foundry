import { describe, expect, it } from 'vitest';
import { defaultMetricsPeriod, metricsPeriodError, parseMetricsDays } from './daily-metrics';

describe('서울 달력 기간', () => {
  it('UTC 날짜 대신 서울 자정에서 기본 최근 7일의 종료일을 바꾼다', () => {
    expect(defaultMetricsPeriod(new Date('2026-12-05T14:59:59Z'))).toEqual({
      from: '2026-11-28',
      to: '2026-12-05',
    });
    expect(defaultMetricsPeriod(new Date('2026-12-05T15:00:00Z'))).toEqual({
      from: '2026-11-29',
      to: '2026-12-06',
    });
  });

  it.each([
    ['0001-01-01', '0001-01-02', null],
    ['2024-02-29', '2024-03-01', null],
    ['2026-11-01', '2026-12-02', null],
    ['9999-12-30', '9999-12-31', null],
    ['2026-11-01', '2026-12-03', 'SUPPORT_124'],
    ['2026-11-01', '2026-11-01', 'SUPPORT_124'],
    ['2026-11-02', '2026-11-01', 'SUPPORT_124'],
    ['0000-01-01', '0000-01-02', 'SUPPORT_124'],
    ['2026-02-29', '2026-03-01', 'SUPPORT_198'],
    ['2026-11-01T00:00:00Z', '2026-12-01', 'SUPPORT_198'],
    ['', '2026-12-01', 'SUPPORT_199'],
  ])('[%s, %s)는 %s', (from, to, error) => {
    expect(metricsPeriodError({ from, to })).toBe(error);
  });
});

it('날짜 행이나 서울 시간대가 없으면 미집계나 0건으로 채우지 않는다', () => {
  const period = { from: '2026-11-01', to: '2026-11-02' };
  expect(parseMetricsDays({ ...period, zone: 'Asia/Seoul', days: [] }, period)).toBeNull();
  expect(parseMetricsDays({ ...period, zone: 'UTC', days: [{}] }, period)).toBeNull();
  expect(
    parseMetricsDays(
      {
        ...period,
        zone: 'Asia/Seoul',
        days: [{ metricDate: period.from, asOf: null }],
      },
      period,
    ),
  ).toBeNull();
});

const period = { from: '2026-12-01', to: '2026-12-02' };
const stored = {
  metricDate: period.from,
  asOf: '2026-12-01T15:00:00Z',
  receivedCount: 0,
  handoffRequestedCount: 0,
  handoffRate: null,
  terminalCount: 0,
  resolvedCount: 0,
  closedCount: 0,
  unconfirmedAiClosureCandidateCount: 0,
  unconfirmedClosureCount: null,
  abandonedCount: null,
  automaticResolutionRate: null,
  recontactRate: null,
};
const group = {
  feature: 'support-faq',
  model: 'synthetic-model',
  provider: null,
  costCurrency: 'USD',
  measuredTokens: null,
  settledCostMicros: 0,
  measuredCostMicros: null,
  estimatedSettledCostMicros: null,
  pendingEstimateMicros: 2,
};
const observed = {
  status: 'OBSERVED',
  groups: [group],
  capturedAt: '2026-12-02T07:00:00.000001Z',
};

function parse(day: object) {
  return parseMetricsDays({ ...period, zone: 'Asia/Seoul', days: [day] }, period)?.[0];
}

describe('날짜별 관측 기준과 비용 상태', () => {
  it.each([
    ['2026-12-01T14:59:59.999999Z', true],
    ['2026-12-01T15:00:00Z', false],
    ['2026-12-01T15:00:00.000001Z', false],
    ['2026-12-02T07:00:00Z', false],
  ])('서울 자정 전까지 부분 집계로 표시한다 (%s)', (asOf, partial) => {
    expect(parse({ ...stored, asOf, aiUsage: observed })).toMatchObject({ asOf, partial });
  });

  it('지원하는 UTC 컷오프가 서울 달력의 10000년으로 넘어가도 부분 집계가 아니다', () => {
    const lastPeriod = { from: '9999-12-30', to: '9999-12-31' };
    const asOf = '9999-12-31T15:00:00Z';
    expect(
      parseMetricsDays(
        {
          ...lastPeriod,
          zone: 'Asia/Seoul',
          days: [{ ...stored, metricDate: lastPeriod.from, asOf, aiUsage: observed }],
        },
        lastPeriod,
      ),
    ).toMatchObject([{ asOf, partial: false }]);
  });

  it('저장된 비용에서 0과 미관측 분류를 보존한다', () => {
    expect(parse({ ...stored, aiUsage: observed })?.aiUsage).toEqual(observed);
  });

  it.each([null, observed.capturedAt])(
    '빈 관측 그룹과 원장 확인 시각을 보존한다 (%s)',
    (capturedAt) => {
      const aiUsage = { status: 'UNOBSERVED', groups: [], capturedAt };
      expect(parse({ ...stored, aiUsage })?.aiUsage).toEqual({ status: 'UNOBSERVED', capturedAt });
    },
  );

  it('상담 집계가 없을 때 유효한 비용 미집계를 보존한다', () => {
    const missing = {
      ...stored,
      asOf: null,
      receivedCount: null,
      handoffRequestedCount: null,
      terminalCount: null,
      resolvedCount: null,
      closedCount: null,
      unconfirmedAiClosureCandidateCount: null,
    };
    expect(
      parse({ ...missing, aiUsage: { status: 'NOT_AGGREGATED', groups: null, capturedAt: null } }),
    ).toEqual({ metricDate: period.from, asOf: null, aiUsage: { status: 'NOT_AGGREGATED' } });
    expect(parse({ ...missing, aiUsage: observed })?.aiUsage).toEqual({ status: 'UNAVAILABLE' });
  });

  it.each([
    { status: 'UNAVAILABLE', groups: null, capturedAt: null },
    { status: 'NOT_AGGREGATED', groups: null, capturedAt: null },
    { ...observed, groups: [] },
    { ...observed, status: 'UNOBSERVED' },
    { ...observed, capturedAt: '2026-02-30T00:00:00Z' },
    { ...observed, groups: [group, group] },
    { ...observed, groups: [group, { ...group, model: 'other', costCurrency: 'KRW' }] },
    { ...observed, groups: [group, { ...group, model: 'other', measuredCostMicros: undefined }] },
    { ...observed, groups: [{ ...group, settledCostMicros: -1 }] },
    { ...observed, groups: [{ ...group, settledCostMicros: Number.MAX_SAFE_INTEGER + 1 }] },
    undefined,
  ])('원장 장애 또는 잘못된 비용만 격리한다 (%j)', (aiUsage) => {
    expect(parse({ ...stored, aiUsage })).toMatchObject({
      receivedCount: 0,
      handoffRate: null,
      aiUsage: { status: 'UNAVAILABLE' },
    });
  });
});
