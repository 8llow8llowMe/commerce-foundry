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
  orderSettlementPanel,
  orderSettlementPreviewFailure,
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

  it('돈 대조가 맞지 않아도 막힌 이유가 없으면 실행할 수 있다 — blocker 로만 판단한다', () => {
    const value = preview({ refundCheck: { ...preview().refundCheck, matched: false } });
    expect(orderSettlementExecutable(value)).toBe(true);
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
