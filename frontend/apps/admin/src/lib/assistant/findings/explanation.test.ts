import { describe, expect, it } from 'vitest';
import { permissionsOf } from '@/lib/auth/permissions';
import { explainableTypes, FINDING_EXPLANATION_JOB } from './explanation';
import { FINDING_TYPES } from './types';

const ID = '9250000000000001';
const code = (value: string, name = '이름') => ({ code: value, name, description: '설명' });
const explanation = (extra: Record<string, unknown> = {}) => ({
  countedAt: '2026-12-30T01:00:00Z',
  scanState: code('COMPLETED'),
  lastCompleteScanAt: '2026-12-30T00:50:00Z',
  openCount: 3,
  severityCounts: [
    { severity: code('CRITICAL', '긴급'), count: 1 },
    { severity: code('WARNING', '주의'), count: 2 },
    { severity: code('INFO', '안내'), count: 0 },
  ],
  sentences: [{ code: 'COUNT', text: '세 건입니다.' }],
  notices: ['안내'],
  ...extra,
});
const view = (value: unknown, extra: Record<string, unknown> = {}) =>
  FINDING_EXPLANATION_JOB.readView(
    {
      explanationId: ID,
      status: code('SUCCEEDED'),
      type: code('OVERDUE_FULFILLMENT', '출고 지연 주문'),
      retryScheduledAt: null,
      failureNotice: null,
      explanation: value,
      ...extra,
    },
    ID,
  );

describe('탐지 결과 설명', () => {
  it('종류는 서버의 종류별 조회 권한과 같이 거른다', () => {
    expect(explainableTypes(permissionsOf('OWNER'))).toEqual(FINDING_TYPES);
    expect(explainableTypes(permissionsOf('MANAGER'))).toEqual([
      'OVERDUE_FULFILLMENT',
      'UNRESOLVED_RETURN',
      'REPEATED_CANCELLATION',
      'HIGH_VALUE_ORDER',
      'SHARED_SHIPPING_ADDRESS',
    ]);
    expect(explainableTypes(['SETTLEMENT_READ'])).toEqual([
      'PAYMENT_UNKNOWN_STUCK',
      'PAYMENT_FAILURE_SPIKE',
    ]);
    expect(explainableTypes(null)).toEqual([]);
  });

  it('접수 응답은 요청한 종류와 같아야 한다', () => {
    const receipt = { explanationId: ID, replayed: false, type: code('OVERDUE_FULFILLMENT') };
    const read = FINDING_EXPLANATION_JOB.readReceipt;
    expect(read(receipt, { type: 'OVERDUE_FULFILLMENT' })).toBe(ID);
    expect(read(receipt, { type: 'HIGH_VALUE_ORDER' })).toBeNull();
  });

  it('건수가 있는 심각도만 남기고, 모르는 문장 코드와 순서는 그대로 둔다', () => {
    const sentences = [
      { code: 'NEXT', text: '나' },
      { code: 'FUTURE', text: '가' },
    ];
    const result = view(explanation({ sentences }))?.result;
    expect(result?.severityCounts.map(({ count }) => count)).toEqual([1, 2]);
    expect(result?.sentences).toEqual(sentences);
    expect(
      view(
        explanation({
          openCount: 0,
          scanState: code('NEVER_COMPLETED'),
          lastCompleteScanAt: null,
        }),
      )?.result?.severityCounts,
    ).toEqual([]);
  });

  it.each([
    ['끝까지 실행했는데 시각이 없음', explanation({ lastCompleteScanAt: null })],
    ['실행한 적이 없는데 시각이 있음', explanation({ scanState: code('NEVER_COMPLETED') })],
    ['문장 없음', explanation({ sentences: [] })],
    ['빈 문장', explanation({ sentences: [{ code: 'RULE', text: '' }] })],
    ['문자열이 아닌 안내', explanation({ notices: [1] })],
    ['음수 건수', explanation({ openCount: -1 })],
  ])('%s은 읽을 수 없는 응답이다', (_label, value) => {
    expect(view(value)).toBeNull();
  });
});
