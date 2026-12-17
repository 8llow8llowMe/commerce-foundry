import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { LOAD_FAILED } from '@/lib/api-errors';
import { DECISION_SESSION_EXPIRED } from './decision';
import {
  ORDER_SETTLEMENT_UNKNOWN,
  orderSettlementBody,
  orderSettlementCount,
  orderSettlementExecutable,
  orderSettlementFailure,
  orderSettlementIntro,
  orderSettlementPanel,
  orderSettlementPartialReturnCap,
  orderSettlementPreviewFailure,
  orderSettlementRestockConfirm,
  orderSettlementRestockLabel,
  orderSettlementSubject,
} from './order-settlement';
import {
  adminClaimOrderSettlementPath,
  type ClaimDetail,
  type ClaimOrderSettlementPreview,
} from './types';

const metadata = (code: string, name = code) => ({ code, name, description: '' });

const claim = (situation = 'ORDER_STATUS_MISMATCH', kinds: string[] = []): ClaimDetail => ({
  claimId: '7',
  orderId: '2',
  type: metadata('CANCELLATION', '결제 후 취소'),
  status: metadata('RESTORATION_FAILED', '재고 복원 실패'),
  expectedRefund: null,
  requestedAt: '2026-11-01T00:00:00Z',
  items: [],
  recovery: {
    situation: metadata(situation),
    nextAutomaticAttemptAt: null,
    retryable: false,
    refundConfirmable: false,
    completable: false,
    cancellationRejectable: false,
    lastDecision: null,
    version: 3,
  },
  decisionHistory: kinds.map((kind) => ({
    kind,
    reason: '합성 사유',
    decidedAt: '2026-11-01T00:00:00Z',
  })),
  returnApproval: null,
  returnDecision: null,
});

const preview = (
  overrides: Partial<ClaimOrderSettlementPreview> = {},
): ClaimOrderSettlementPreview => ({
  claimId: '7',
  orderId: '2',
  version: 3,
  action: metadata('CANCEL_ORDER', '주문 취소 완료'),
  blocker: null,
  settleable: true,
  orderStatus: metadata('CANCEL_REQUESTED', '취소 요청'),
  nextOrderStatus: metadata('CANCELED', '취소 완료'),
  restoresStock: true,
  refundCheck: {
    paid: { amount: 30000, currency: 'KRW' },
    settledRefund: { amount: 30000, currency: 'KRW' },
    expectedSettledRefund: { amount: 30000, currency: 'KRW' },
    matched: true,
  },
  notices: [],
  ...overrides,
});

const apiError = (
  kind: ConstructorParameters<typeof ApiError>[0],
  status: number | null,
  code: string | null,
  message: string | null = null,
) => new ApiError(kind, status, code, message, []);

describe('주문 정리 경로', () => {
  it('클레임 상세 아래 order-settlement 이다', () => {
    expect(adminClaimOrderSettlementPath('7')).toBe('/api/v1/admin/claims/7/order-settlement');
  });
});

describe('orderSettlementPanel', () => {
  it('주문 상태 불일치에서만 칸을 둔다', () => {
    expect(orderSettlementPanel(claim(), true)).toBe('panel');
    expect(orderSettlementPanel(claim('RESTORATION_REJECTED'), true)).toBe('hidden');
    expect(orderSettlementPanel(claim('NO_ACTION'), null)).toBe('hidden');
  });

  it('대표가 아니면 안내만, 역할을 모르면 칸을 둔다', () => {
    expect(orderSettlementPanel(claim(), false)).toBe('ownerOnly');
    expect(orderSettlementPanel(claim(), null)).toBe('panel');
  });
});

describe('orderSettlementExecutable · orderSettlementBody', () => {
  it('정리할 수 있으면 미리보기 값을 그대로 싣고 사유 앞뒤 공백을 뺀다', () => {
    expect(orderSettlementExecutable(preview())).toBe(true);
    expect(orderSettlementBody(preview(), '  합성 사유  ')).toEqual({
      expectedVersion: 3,
      expectedOrderStatus: 'CANCEL_REQUESTED',
      expectedAction: 'CANCEL_ORDER',
      reason: '합성 사유',
    });
  });

  it.each([
    {
      name: '막힌 이유가 있음(설정 이유라 정리 방법은 참고로 실림)',
      value: preview({ blocker: metadata('AUTO_PROCESSING_OFF'), settleable: false }),
    },
    {
      name: '정리 방법이 없음',
      value: preview({
        action: null,
        blocker: metadata('ORDER_NOT_SETTLEABLE'),
        settleable: false,
      }),
    },
    { name: '판정은 열렸는데 정리 방법이 없음', value: preview({ action: null }) },
    { name: '주문 상태가 없음', value: preview({ orderStatus: null }) },
    {
      name: 'blocker 가 있으면 settleable 이 true 여도 막는다',
      value: preview({ blocker: metadata('FEATURE_OFF') }),
    },
  ])('$name 이면 실행하지 않는다', ({ value }) => {
    expect(orderSettlementExecutable(value)).toBe(false);
    expect(orderSettlementBody(value, '합성 사유')).toBeNull();
  });

  it('blocker 가 null 이고 matched 가 false 인 미리보기도 실행할 수 있다 — 화면은 matched 로 판단하지 않고 blocker 로만 판단한다', () => {
    const value = preview({ refundCheck: { ...preview().refundCheck, matched: false } });
    expect(orderSettlementExecutable(value)).toBe(true);
  });
});

describe('반품 주문 정리(#695 PR-4)', () => {
  const returned = (refundCheck: Partial<ClaimOrderSettlementPreview['refundCheck']> = {}) =>
    preview({
      action: metadata('COMPLETE_RETURN', '반품 완료'),
      orderStatus: metadata('RETURN_REQUESTED', '반품 요청'),
      nextOrderStatus: metadata('RETURNED', '반품 완료'),
      refundCheck: {
        paid: { amount: 30000, currency: 'KRW' },
        settledRefund: { amount: 10000, currency: 'KRW' },
        returnDeduction: { amount: 3000, currency: 'KRW' },
        expectedSettledRefund: null,
        matched: true,
        ...refundCheck,
      },
    });

  it('반품 정리 방법도 미리보기 code 를 그대로 expectedAction 으로 싣는다', () => {
    expect(orderSettlementBody(returned(), '합성 사유')).toEqual({
      expectedVersion: 3,
      expectedOrderStatus: 'RETURN_REQUESTED',
      expectedAction: 'COMPLETE_RETURN',
      reason: '합성 사유',
    });
    // 모르는 정리 방법도 그대로 돌려보낸다(서버가 판정을 다시 한다)
    expect(
      orderSettlementBody(preview({ action: metadata('FUTURE_ACTION') }), '합성 사유')
        ?.expectedAction,
    ).toBe('FUTURE_ACTION');
  });

  it('문구의 유형 이름은 클레임 유형 code 로 고르고, 모르는 유형은 "클레임" 이다', () => {
    expect(orderSettlementSubject(claim())).toBe('취소');
    expect(orderSettlementSubject({ type: metadata('RETURN', '반품') })).toBe('반품');
    expect(orderSettlementSubject({ type: metadata('EXCHANGE', '교환') })).toBe('클레임');
  });

  it('머리 설명은 유형에 맞춘 조사로 쓴다', () => {
    expect(orderSettlementIntro('취소')).toBe(
      '환불은 기록됐지만 주문 상태가 맞지 않아 멈춘 취소를 정리합니다.',
    );
    expect(orderSettlementIntro('반품')).toBe(
      '환불은 기록됐지만 주문 상태가 맞지 않아 멈춘 반품을 정리합니다.',
    );
    expect(orderSettlementIntro('클레임')).toContain('멈춘 클레임을');
  });

  it('재고 복원 문구는 restoresStock 만 따른다', () => {
    expect(orderSettlementRestockLabel('반품', true)).toBe('이 반품의 수량을 재고로 되돌립니다');
    expect(orderSettlementRestockLabel('반품', false)).toBe('재고를 되돌리지 않습니다');
    expect(orderSettlementRestockConfirm('반품', true)).toContain(
      '정리하면 이 반품의 수량을 재고로 되돌립니다',
    );
    expect(orderSettlementRestockConfirm('반품', false)).toBe('재고는 되돌리지 않습니다.');
  });

  it('일부 반품(있어야 할 환불 합 null · 반품 차감 있음 · 대조 맞음)이면 상한 대조로 본다', () => {
    expect(orderSettlementPartialReturnCap(returned().refundCheck)).toBe(true);
  });

  it.each([
    { name: '대조가 맞지 않음', value: { matched: false } },
    { name: '반품 차감 없음(반품 없음)', value: { returnDeduction: null } },
    { name: '반품 차감 필드가 없음(PR-3 응답)', value: { returnDeduction: undefined } },
    {
      name: '있어야 할 환불 합이 있음(전량 반품)',
      value: { expectedSettledRefund: { amount: 27000, currency: 'KRW' as const } },
    },
  ])('$name 이면 상한 대조 표시가 아니다', ({ value }) => {
    expect(orderSettlementPartialReturnCap(returned(value).refundCheck)).toBe(false);
  });
});

describe('orderSettlementCount', () => {
  it('누적 이력의 주문 정리만 센다', () => {
    expect(orderSettlementCount(claim())).toBe(0);
    expect(
      orderSettlementCount(claim(undefined, ['REFUND_CONFIRMATION', 'ORDER_SETTLEMENT'])),
    ).toBe(1);
    expect(orderSettlementCount({ ...claim(), decisionHistory: undefined })).toBe(0);
  });
});

describe('orderSettlementPreviewFailure', () => {
  it('401 · 403 은 공통 안내다', () => {
    expect(orderSettlementPreviewFailure(apiError('unauthorized', 401, null))).toEqual({
      kind: 'access',
      denied: 'unauthorized',
    });
    expect(orderSettlementPreviewFailure(apiError('forbidden', 403, 'SECURITY_005'))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
  });

  it('코드가 있는 4xx 는 서버 문구, 그 밖은 불러오기 실패다', () => {
    expect(
      orderSettlementPreviewFailure(apiError('notFound', 404, 'ORDER_032', '없는 클레임입니다.')),
    ).toEqual({ kind: 'failed', message: '없는 클레임입니다.' });
    expect(orderSettlementPreviewFailure(apiError('network', null, null))).toEqual({
      kind: 'failed',
      message: LOAD_FAILED,
    });
    expect(orderSettlementPreviewFailure(new Error('boom'))).toEqual({
      kind: 'failed',
      message: LOAD_FAILED,
    });
  });
});

describe('orderSettlementFailure', () => {
  it('쓰기 401 은 입력을 지키는 폼 오류, 403 은 공통 안내다', () => {
    expect(orderSettlementFailure(apiError('unauthorized', 401, null))).toEqual({
      kind: 'form',
      message: DECISION_SESSION_EXPIRED,
    });
    expect(orderSettlementFailure(apiError('forbidden', 403, 'SECURITY_005'))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
  });

  it.each(['ORDER_170', 'ORDER_148', 'ORDER_151'])('%s 는 사유 칸 오류다', (code) => {
    expect(orderSettlementFailure(apiError('server', 400, code, '사유 문구'))).toEqual({
      kind: 'reason',
      message: '사유 문구',
    });
  });

  it.each([
    ['ORDER_074', 409, 'conflict'],
    ['ORDER_075', 409, 'conflict'],
    ['ORDER_040', 503, 'unavailable'],
    ['ORDER_077', 503, 'unavailable'],
  ] as const)('%s 는 서버 문구로 실행 버튼을 닫는다', (code, status, kind) => {
    expect(orderSettlementFailure(apiError(kind, status, code, '서버 문구'))).toEqual({
      kind: 'blocked',
      message: '서버 문구',
    });
  });

  it.each([
    ['ORDER_037', 409, 'conflict'],
    ['ORDER_041', 409, 'conflict'],
    ['ORDER_076', 409, 'conflict'],
    ['ORDER_169', 400, 'server'],
    ['ORDER_176', 400, 'server'],
    ['ORDER_177', 400, 'server'],
    ['ORDER_166', 400, 'server'],
    ['ORDER_032', 404, 'notFound'],
    ['ORDER_999', 409, 'conflict'],
  ] as const)('%s 는 서버 문구를 보이고 상세 · 미리보기를 다시 읽는다', (code, status, kind) => {
    expect(orderSettlementFailure(apiError(kind, status, code, '서버 문구'))).toEqual({
      kind: 'reload',
      message: '서버 문구',
    });
  });

  it.each([
    ['결과 모름 504', apiError('unknownOutcome', 504, null)],
    ['연결 끊김', apiError('network', null, null)],
    ['알 수 없는 5xx', apiError('server', 500, 'ORDER_026', '서버 문구')],
    ['ApiError 가 아님', new Error('boom')],
  ])('%s 는 결과를 모른다고 알리고 다시 읽는다', (_name, cause) => {
    expect(orderSettlementFailure(cause)).toEqual({
      kind: 'reload',
      message: ORDER_SETTLEMENT_UNKNOWN,
    });
  });
});
