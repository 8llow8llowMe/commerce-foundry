import { describe, expect, it } from 'vitest';
import {
  aiResponseCell,
  automaticResolutionCell,
  defaultMetricsPeriod,
  formatQualityRate,
  metricsPeriodError,
  parseAiResponse,
  parseAutomaticResolution,
  parseMetricsDays,
  parseRecontact,
  recontactCell,
} from './daily-metrics';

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
    ).toEqual({
      metricDate: period.from,
      asOf: null,
      aiUsage: { status: 'NOT_AGGREGATED' },
      aiResponse: { status: 'NOT_PROVIDED' },
      recontact: { status: 'NOT_PROVIDED' },
      automaticResolution: { status: 'NOT_PROVIDED' },
    });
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

const observedAt = '2026-12-02T07:00:00.123456Z';
const aiObserved = {
  status: 'OBSERVED',
  failureCount: 1,
  eligibleCallCount: 8,
  failureRate: 0.125,
  pendingCount: 2,
  notSentCount: 0,
  abandonedCount: 1,
  provisional: true,
  observedAt,
};
const aiClosed = {
  failureCount: null,
  eligibleCallCount: null,
  failureRate: null,
  pendingCount: null,
  notSentCount: null,
  abandonedCount: null,
  provisional: null,
  observedAt: null,
};
const recontactObserved = {
  status: 'OBSERVED',
  observationDays: 7,
  eligibleTerminalCount: 4,
  recontactedCount: 1,
  rate: 0.25,
  excludedGuestTerminalCount: 3,
};
const recontactNull = {
  observationDays: null,
  eligibleTerminalCount: null,
  recontactedCount: null,
  rate: null,
  excludedGuestTerminalCount: null,
};

const resolutionObserved = {
  status: 'OBSERVED',
  observationDays: 7,
  maturedTerminalCount: 8,
  confirmedResolutionCount: 1,
  rate: 0.125,
};
const resolutionNull = {
  observationDays: null,
  maturedTerminalCount: null,
  confirmedResolutionCount: null,
  rate: null,
};

describe('AI 응답 실패율', () => {
  it.each(['DAY_OPEN', 'UNAVAILABLE'])('%s 는 나머지 칸이 모두 null 이어야 한다', (status) => {
    expect(parseAiResponse({ status, ...aiClosed })).toEqual({ status });
    expect(parseAiResponse({ status, ...aiClosed, failureCount: 0 })).toEqual({
      status: 'UNAVAILABLE',
    });
  });

  it('관측 값과 잠정 표시를 보존하고 대기 건수로 잠정을 보인다', () => {
    const parsed = parseAiResponse(aiObserved);
    expect(parsed).toEqual(aiObserved);
    expect(aiResponseCell(parsed)).toEqual({
      value: '12.5%',
      notes: ['실패 1 / 대상 8', '잠정 (대기 2건)'],
    });
  });

  it('대상 호출이 0건이면 0% 가 아니라 미산출이다', () => {
    const none = {
      ...aiObserved,
      status: 'NO_ELIGIBLE_CALLS',
      failureCount: 0,
      eligibleCallCount: 0,
      failureRate: null,
      pendingCount: 0,
      provisional: false,
    };
    const parsed = parseAiResponse(none);
    expect(parsed).toMatchObject({ status: 'NO_ELIGIBLE_CALLS', failureRate: null });
    expect(aiResponseCell(parsed)).toEqual({ value: '미산출', notes: ['실패 0 / 대상 0'] });
  });

  it('실패가 없는 관측은 0.0% 다', () => {
    const parsed = parseAiResponse({
      ...aiObserved,
      failureCount: 0,
      failureRate: 0,
      pendingCount: 0,
      provisional: false,
    });
    expect(aiResponseCell(parsed)).toEqual({ value: '0.0%', notes: ['실패 0 / 대상 8'] });
  });

  it.each([
    { ...aiObserved, failureRate: 1.5 },
    { ...aiObserved, failureRate: null },
    { ...aiObserved, provisional: false },
    { ...aiObserved, provisional: null },
    { ...aiObserved, failureCount: 9 },
    { ...aiObserved, eligibleCallCount: 0 },
    { ...aiObserved, observedAt: '2026-12-02T07:00:00+09:00' },
    { ...aiObserved, observedAt: null },
    { ...aiObserved, pendingCount: -1 },
    { ...aiObserved, status: 'NO_ELIGIBLE_CALLS' },
    { ...aiObserved, status: 'UNKNOWN' },
    null,
  ])('계약 위반은 이 칸만 조회 불가로 격리한다 (%j)', (value) => {
    expect(parseAiResponse(value)).toEqual({ status: 'UNAVAILABLE' });
  });

  it('당일 · 조회 불가 표시', () => {
    expect(aiResponseCell({ status: 'DAY_OPEN' }).value).toBe('당일 집계 전');
    expect(aiResponseCell({ status: 'UNAVAILABLE' }).value).toBe('조회 불가');
  });

  it('칸이 아예 없으면(배포 전) 계약 위반이 아니라 미제공이다', () => {
    expect(parseAiResponse(undefined)).toEqual({ status: 'NOT_PROVIDED' });
    expect(aiResponseCell({ status: 'NOT_PROVIDED' })).toEqual({ value: '미제공', notes: [] });
  });
});

describe('재문의율', () => {
  it('꺼짐은 나머지가 모두 null 이고 미산출로 보인다', () => {
    const parsed = parseRecontact({ status: 'DISABLED', ...recontactNull }, null);
    expect(parsed).toEqual({ status: 'DISABLED' });
    expect(recontactCell(parsed).value).toBe('미산출');
  });

  it('관측 중은 관측 일수만 값이다', () => {
    const parsed = parseRecontact(
      { ...recontactNull, status: 'OBSERVING', observationDays: 7 },
      null,
    );
    expect(parsed).toEqual({ status: 'OBSERVING', observationDays: 7 });
    expect(recontactCell(parsed)).toEqual({ value: '관측 중(7일)', notes: [] });
  });

  it('관측 값은 기존 recontactRate 와 같아야 하고 비회원 제외 수를 함께 보인다', () => {
    const parsed = parseRecontact(recontactObserved, 0.25);
    expect(parsed).toEqual(recontactObserved);
    expect(recontactCell(parsed)).toEqual({
      value: '25.0%',
      notes: ['회원 기준', '재문의 1 / 종료 4', '비회원 제외 3건'],
    });
    expect(parseRecontact(recontactObserved, null)).toEqual({ status: 'INVALID' });
    expect(parseRecontact(recontactObserved, 0.3)).toEqual({ status: 'INVALID' });
  });

  it('비회원 제외 수가 아직 없거나 null 이어도 받는다', () => {
    const withoutExcluded: Record<string, unknown> = { ...recontactObserved };
    delete withoutExcluded.excludedGuestTerminalCount;
    expect(parseRecontact(withoutExcluded, 0.25)).toMatchObject({
      status: 'OBSERVED',
      excludedGuestTerminalCount: null,
    });
    expect(
      parseRecontact({ ...recontactObserved, excludedGuestTerminalCount: null }, 0.25),
    ).toMatchObject({ excludedGuestTerminalCount: null });
  });

  it('대상 종료가 0건이면 미산출이다', () => {
    const parsed = parseRecontact(
      {
        status: 'NO_ELIGIBLE_TERMINALS',
        observationDays: 7,
        eligibleTerminalCount: 0,
        recontactedCount: 0,
        rate: null,
        excludedGuestTerminalCount: 2,
      },
      null,
    );
    expect(recontactCell(parsed)).toEqual({
      value: '미산출',
      notes: ['회원 기준', '재문의 0 / 종료 0', '비회원 제외 2건'],
    });
  });

  it('관측 기간이 7일보다 짧으면 비회원 일부 포함으로 보인다', () => {
    const parsed = parseRecontact({ ...recontactObserved, observationDays: 3 }, 0.25);
    expect(recontactCell(parsed).notes[0]).toBe('비회원 일부 포함');
  });

  it('칸이 아예 없으면(배포 전) 미제공이고, 그때 recontactRate 가 있으면 확인 불가다', () => {
    expect(parseRecontact(undefined, null)).toEqual({ status: 'NOT_PROVIDED' });
    expect(parseRecontact(undefined, 0.2)).toEqual({ status: 'INVALID' });
    expect(recontactCell({ status: 'NOT_PROVIDED' }).value).toBe('미제공');
  });

  it.each([
    [{ ...recontactNull, status: 'DISABLED', observationDays: 7 }, null],
    [{ ...recontactNull, status: 'DISABLED' }, 0.1],
    [{ ...recontactNull, status: 'OBSERVING', observationDays: 0 }, null],
    [
      { ...recontactNull, status: 'OBSERVING', observationDays: 7, excludedGuestTerminalCount: 1 },
      null,
    ],
    [{ ...recontactObserved, rate: 1.2 }, 1.2],
    [{ ...recontactObserved, recontactedCount: 5 }, 0.25],
    [{ ...recontactObserved, excludedGuestTerminalCount: -1 }, 0.25],
    [{ ...recontactObserved, status: 'NO_ELIGIBLE_TERMINALS' }, null],
    [recontactObserved, 1.5],
    [recontactObserved, '0.25'],
    [null, null],
  ])('계약 위반은 확인 불가로 격리한다 (%j)', (value, legacy) => {
    expect(parseRecontact(value, legacy)).toEqual({ status: 'INVALID' });
    expect(recontactCell({ status: 'INVALID' }).value).toBe('확인 불가');
  });
});

describe('자동 해결률', () => {
  it('꺼짐은 나머지가 모두 null 이고 미산출로 보인다', () => {
    const parsed = parseAutomaticResolution({ status: 'DISABLED', ...resolutionNull }, null);
    expect(parsed).toEqual({ status: 'DISABLED' });
    expect(automaticResolutionCell(parsed)).toEqual({ value: '미산출', notes: ['관측 꺼짐'] });
  });

  it.each([
    ['BEFORE_EVIDENCE', { value: '미산출', notes: ['고객 확인 기록 전'] }],
    ['OBSERVING', { value: '관측 중(7일)', notes: [] }],
  ])('%s 는 관측 일수만 값이다', (status, cell) => {
    const parsed = parseAutomaticResolution(
      { ...resolutionNull, status, observationDays: 7 },
      null,
    );
    expect(parsed).toEqual({ status, observationDays: 7 });
    expect(automaticResolutionCell(parsed)).toEqual(cell);
  });

  it('종료가 없으면 0% 가 아니라 종료 없음이다', () => {
    const none = {
      ...resolutionObserved,
      status: 'NO_ELIGIBLE_TERMINALS',
      maturedTerminalCount: 0,
      confirmedResolutionCount: 0,
      rate: null,
    };
    const parsed = parseAutomaticResolution(none, null);
    expect(parsed).toEqual(none);
    expect(automaticResolutionCell(parsed)).toEqual({ value: '미산출', notes: ['종료 없음'] });
  });

  it('관측 값은 기존 automaticResolutionRate 와 같아야 하고 분자 · 분모를 함께 보인다', () => {
    const parsed = parseAutomaticResolution(resolutionObserved, 0.125);
    expect(parsed).toEqual(resolutionObserved);
    expect(automaticResolutionCell(parsed)).toEqual({
      value: '12.5%',
      notes: ['고객 확인 1 / 종료 8'],
    });
  });

  it('고객 확인이 없는 관측은 0.0% 다', () => {
    const parsed = parseAutomaticResolution(
      { ...resolutionObserved, confirmedResolutionCount: 0, rate: 0 },
      0,
    );
    expect(automaticResolutionCell(parsed)).toEqual({
      value: '0.0%',
      notes: ['고객 확인 0 / 종료 8'],
    });
  });

  it('칸이 아예 없으면(배포 전) 미제공이고, 그때 automaticResolutionRate 가 있으면 확인 불가다', () => {
    expect(parseAutomaticResolution(undefined, null)).toEqual({ status: 'NOT_PROVIDED' });
    expect(automaticResolutionCell({ status: 'NOT_PROVIDED' })).toEqual({
      value: '미제공',
      notes: [],
    });
    expect(parseAutomaticResolution(undefined, 0.5)).toEqual({ status: 'INVALID' });
  });

  it.each([
    [{ ...resolutionNull, status: 'DISABLED', observationDays: 7 }, null],
    [{ ...resolutionNull, status: 'DISABLED', maturedTerminalCount: 0 }, null],
    [{ ...resolutionNull, status: 'DISABLED' }, 0.1],
    [{ ...resolutionNull, status: 'BEFORE_EVIDENCE' }, null],
    [{ ...resolutionNull, status: 'BEFORE_EVIDENCE', observationDays: 7, rate: 0 }, null],
    [{ ...resolutionNull, status: 'OBSERVING', observationDays: 0 }, null],
    [{ ...resolutionNull, status: 'OBSERVING', observationDays: 7 }, 0],
    [{ status: 'OBSERVING', observationDays: 7 }, null],
    [{ ...resolutionObserved, status: 'NO_ELIGIBLE_TERMINALS' }, null],
    [
      {
        ...resolutionObserved,
        status: 'NO_ELIGIBLE_TERMINALS',
        maturedTerminalCount: 0,
        confirmedResolutionCount: 0,
        rate: 0,
      },
      0,
    ],
    [resolutionObserved, null],
    [resolutionObserved, 0.3],
    [resolutionObserved, 1.5],
    [resolutionObserved, '0.125'],
    [{ ...resolutionObserved, rate: null }, null],
    [{ ...resolutionObserved, rate: 1.2 }, 1.2],
    [{ ...resolutionObserved, confirmedResolutionCount: 9 }, 0.125],
    [{ ...resolutionObserved, maturedTerminalCount: 0, confirmedResolutionCount: 0, rate: 0 }, 0],
    [{ ...resolutionObserved, confirmedResolutionCount: -1 }, 0.125],
    [{ ...resolutionObserved, status: 'UNKNOWN' }, 0.125],
    [null, null],
  ])('계약 위반은 확인 불가로 격리한다 (%j)', (value, legacy) => {
    expect(parseAutomaticResolution(value, legacy)).toEqual({ status: 'INVALID' });
    expect(automaticResolutionCell({ status: 'INVALID' }).value).toBe('확인 불가');
  });
});

describe('날짜 행의 품질 칸', () => {
  it('recontactRate 에 0~1 소수를 받는다', () => {
    expect(
      parse({
        ...stored,
        recontactRate: 0.25,
        aiUsage: observed,
        aiResponse: aiObserved,
        recontact: recontactObserved,
      }),
    ).toMatchObject({ recontact: { status: 'OBSERVED', rate: 0.25 } });
  });

  it.each([1.5, -0.1, '0.25'])(
    '범위 밖 recontactRate(%j)는 응답 전체가 아니라 재문의 칸만 격리한다',
    (rate) => {
      expect(
        parse({ ...stored, recontactRate: rate, aiUsage: observed, recontact: recontactObserved }),
      ).toMatchObject({ receivedCount: 0, recontact: { status: 'INVALID' } });
    },
  );

  it('automaticResolutionRate 는 관측된 자동 해결률과 같을 때 받는다', () => {
    expect(
      parse({
        ...stored,
        automaticResolutionRate: 0.125,
        aiUsage: observed,
        automaticResolution: resolutionObserved,
      }),
    ).toMatchObject({ automaticResolution: resolutionObserved });
  });

  it.each([0.5, 1.5, '0.125'])(
    '어긋난 automaticResolutionRate(%j)는 응답 전체가 아니라 자동 해결 칸만 격리한다',
    (rate) => {
      expect(
        parse({
          ...stored,
          automaticResolutionRate: rate,
          aiUsage: observed,
          automaticResolution: resolutionObserved,
        }),
      ).toMatchObject({ receivedCount: 0, automaticResolution: { status: 'INVALID' } });
    },
  );

  it.each(['unconfirmedClosureCount', 'abandonedCount'])(
    '근거가 없는 %s 는 계속 null 이어야 한다',
    (key) => {
      expect(parse({ ...stored, [key]: 0, aiUsage: observed })).toBeUndefined();
    },
  );

  it('스냅숏이 없는 날에도 AI 응답 실패율 · 재문의율 · 자동 해결률을 붙인다', () => {
    const missing = {
      ...stored,
      asOf: null,
      receivedCount: null,
      handoffRequestedCount: null,
      terminalCount: null,
      resolvedCount: null,
      closedCount: null,
      unconfirmedAiClosureCandidateCount: null,
      recontactRate: 0.25,
      automaticResolutionRate: 0.125,
      aiUsage: { status: 'NOT_AGGREGATED', groups: null, capturedAt: null },
      aiResponse: aiObserved,
      recontact: recontactObserved,
      automaticResolution: resolutionObserved,
    };
    expect(parse(missing)).toEqual({
      metricDate: period.from,
      asOf: null,
      aiUsage: { status: 'NOT_AGGREGATED' },
      aiResponse: aiObserved,
      recontact: recontactObserved,
      automaticResolution: resolutionObserved,
    });
  });

  it('비율 표시는 소수 1~2자리이고 null 은 미산출이다', () => {
    expect(formatQualityRate(null)).toBe('미산출');
    expect(formatQualityRate(0.1234)).toBe('12.34%');
    expect(formatQualityRate(1)).toBe('100.0%');
  });
});
