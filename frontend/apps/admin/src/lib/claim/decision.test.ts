import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { canManageSettlement } from '@/lib/auth/permissions';
import {
  CANCELLATION_REJECT_ALREADY_REFUNDED,
  CANCELLATION_REJECT_NOT_VERIFIED,
  CANCELLATION_REJECT_UNAVAILABLE,
  CANCELLATION_REJECT_UNKNOWN,
  DECISION_CHOICE_HINT,
  DECISION_FAILED,
  DECISION_REASON_MAX,
  DECISION_SESSION_EXPIRED,
  DECISION_UNKNOWN,
  REASON_INVALID_CHARACTER,
  REASON_REQUIRED,
  REASON_TOO_LONG,
  decisionActions,
  decisionFailure,
  decisionNeedsOwner,
  decisionPath,
  decisionReasonError,
  normalizeDecisionReason,
  showsDecisionChoiceHint,
} from './decision';
import type { ClaimDetail } from './types';

const apiError = (
  kind: ConstructorParameters<typeof ApiError>[0],
  status: number | null,
  code: string | null,
  message: string | null = null,
) => new ApiError(kind, status, code, message, []);

const claim = (
  flags: {
    refundConfirmable?: boolean;
    completable?: boolean;
    cancellationRejectable?: boolean;
  } = {},
  type = 'CANCELLATION',
) =>
  ({
    claimId: '7',
    orderId: '2',
    type: { code: type, name: type, description: '' },
    status: { code: 'REFUND_FAILED', name: '환불 실패', description: '' },
    expectedRefund: null,
    requestedAt: '2026-11-01T00:00:00Z',
    items: [],
    recovery: {
      situation: { code: 'REFUND_REJECTED', name: '환불 거절', description: '' },
      nextAutomaticAttemptAt: null,
      retryable: false,
      refundConfirmable: flags.refundConfirmable ?? false,
      completable: flags.completable ?? false,
      cancellationRejectable: flags.cancellationRejectable ?? false,
      lastDecision: null,
      version: 3,
    },
    returnApproval: null,
    returnDecision: null,
  }) satisfies ClaimDetail;

describe('수동 환불 확정 오류', () => {
  it('환불 경로 유효성 오류를 입력 칸으로 돌린다', () => {
    expect(decisionFailure(apiError('validation', 400, 'ORDER_175'))).toEqual({
      kind: 'channel',
      message: '실제로 환불한 경로를 선택해 주세요.',
    });
  });

  it('환불 미확정의 원인별 서버 안내를 유지한다', () => {
    const message = '외부 환불 대기 기간이 끝난 뒤 다시 확정해 주세요.';
    expect(decisionFailure(apiError('conflict', 409, 'ORDER_062', message))).toEqual({
      kind: 'form',
      message,
    });
  });

  it('결제 기록 확인 불가는 입력을 유지하고 같은 경로와 사유로 안내한다', () => {
    expect(decisionFailure(apiError('unavailable', 503, 'ORDER_063'))).toEqual({
      kind: 'form',
      message: expect.stringContaining('같은 경로와 사유로'),
    });
  });
});

describe('결제사 밖 환불 근거 오류(#879)', () => {
  it.each([
    ['ORDER_180', 'refundedOn'],
    ['ORDER_181', 'transferReference'],
  ])('%s 는 칸 이름이 request 로 와도 코드로 %s 칸에 붙인다', (code, field) => {
    const cause = new ApiError('validation', 400, code, '서버 문구', [
      { code, field: 'request', message: '서버 문구' },
    ]);
    expect(decisionFailure(cause, 'refundConfirmation')).toEqual({
      kind: 'evidence',
      field,
      message: '서버 문구',
    });
  });
});

describe('decisionPath', () => {
  it('같은 출처 /api/v1 의 확정 · 종결 경로다(BFF 범용 프록시가 넘긴다)', () => {
    expect(decisionPath('refundConfirmation', '7')).toBe(
      '/api/v1/admin/claims/7/refund-confirmation',
    );
    expect(decisionPath('completion', '7')).toBe('/api/v1/admin/claims/7/completion');
    expect(decisionPath('cancellationRejection', '7')).toBe(
      '/api/v1/admin/claims/7/cancellation-rejection',
    );
  });
});

describe('canManageSettlement', () => {
  it('대표(ADMIN · OWNER)만 true, MANAGER · STAFF 는 false, 역할을 모르면 null', () => {
    expect(canManageSettlement('ADMIN')).toBe(true);
    expect(canManageSettlement('OWNER')).toBe(true);
    expect(canManageSettlement('MANAGER')).toBe(false);
    expect(canManageSettlement('STAFF')).toBe(false);
    expect(canManageSettlement(null)).toBeNull();
  });
});

describe('decisionActions · decisionNeedsOwner', () => {
  it('서버 플래그가 true 인 결정만 보인다', () => {
    expect(decisionActions(claim(), true)).toEqual([]);
    expect(decisionActions(claim({ refundConfirmable: true }), true)).toEqual([
      'refundConfirmation',
    ]);
    expect(decisionActions(claim({ completable: true }), true)).toEqual(['completion']);
  });

  it('대표가 아니면(false) 숨기고 안내를 두며, 역할을 모르면(null) 숨기지 않는다', () => {
    const confirmable = claim({ refundConfirmable: true });
    expect(decisionActions(confirmable, false)).toEqual([]);
    expect(decisionNeedsOwner(confirmable, false)).toBe(true);
    expect(decisionActions(confirmable, null)).toEqual(['refundConfirmation']);
    expect(decisionNeedsOwner(confirmable, null)).toBe(false);
    // 플래그가 없으면 권한 안내도 없다
    expect(decisionNeedsOwner(claim(), false)).toBe(false);
  });

  it('승인된 반품도 유형을 보지 않고 서버 플래그대로 보인다(#17 B2b) · 대표 전용 규칙은 같다', () => {
    const ret = claim({ refundConfirmable: true, completable: true }, 'RETURN');
    expect(decisionActions(ret, true)).toEqual(['refundConfirmation', 'completion']);
    expect(decisionActions(ret, null)).toEqual(['refundConfirmation', 'completion']);
    expect(decisionActions(ret, false)).toEqual([]);
    expect(decisionNeedsOwner(ret, false)).toBe(true);
    // 접수 · 거절 반품처럼 서버가 플래그를 주지 않으면 버튼도 안내도 없다
    const pending = claim({}, 'RETURN');
    expect(decisionActions(pending, true)).toEqual([]);
    expect(decisionNeedsOwner(pending, false)).toBe(false);
  });
});

describe('decisionActions · 취소 거절(#816)', () => {
  it('cancellationRejectable 이 true 이고 대표일 때만 취소 거절이 보인다', () => {
    const rejectable = claim({ cancellationRejectable: true });
    expect(decisionActions(rejectable, true)).toEqual(['cancellationRejection']);
    // 역할을 모르면 숨기지 않고 서버 403 에 맡긴다
    expect(decisionActions(rejectable, null)).toEqual(['cancellationRejection']);
    // 플래그가 false 면 대표여도 없다
    expect(decisionActions(claim(), true)).toEqual([]);
  });

  it('대표가 아니면 숨기고 대표 전용 안내를 둔다 — 플래그가 없으면 안내도 없다', () => {
    const rejectable = claim({ cancellationRejectable: true });
    expect(decisionActions(rejectable, false)).toEqual([]);
    expect(decisionNeedsOwner(rejectable, false)).toBe(true);
    expect(decisionNeedsOwner(rejectable, true)).toBe(false);
    expect(decisionNeedsOwner(rejectable, null)).toBe(false);
    expect(decisionNeedsOwner(claim(), false)).toBe(false);
  });

  it('결제사 거절 환불 실패에서는 확정과 취소 거절이 함께 보이고 고르라는 안내가 따른다', () => {
    const both = claim({ refundConfirmable: true, cancellationRejectable: true });
    const actions = decisionActions(both, true);
    expect(actions).toEqual(['refundConfirmation', 'cancellationRejection']);
    expect(showsDecisionChoiceHint(actions)).toBe(true);
    expect(DECISION_CHOICE_HINT).toContain('결제사 관리 화면과 송금 내역');
    // 하나만 열리면 안내는 필요 없다
    expect(showsDecisionChoiceHint(decisionActions(claim({ refundConfirmable: true }), true))).toBe(
      false,
    );
    expect(
      showsDecisionChoiceHint(decisionActions(claim({ cancellationRejectable: true }), true)),
    ).toBe(false);
  });
});

describe('decisionReasonError · normalizeDecisionReason', () => {
  it('비었거나 공백(전각 공백 · 줄 구분자 포함)만이면 필수 문구다', () => {
    expect(decisionReasonError('')).toBe(REASON_REQUIRED);
    expect(decisionReasonError('   ')).toBe(REASON_REQUIRED);
    expect(decisionReasonError('　 ')).toBe(REASON_REQUIRED);
  });

  it('앞뒤 공백을 빼고 보낸다', () => {
    expect(normalizeDecisionReason('  결제 관리 화면에서 취소 완료 확인 ')).toBe(
      '결제 관리 화면에서 취소 완료 확인',
    );
    expect(decisionReasonError('  확인함 ')).toBeNull();
  });

  it('200자를 넘으면 길이 문구다(앞뒤 공백은 세지 않는다)', () => {
    expect(decisionReasonError('가'.repeat(DECISION_REASON_MAX))).toBeNull();
    expect(decisionReasonError(` ${'가'.repeat(DECISION_REASON_MAX)} `)).toBeNull();
    expect(decisionReasonError('가'.repeat(DECISION_REASON_MAX + 1))).toBe(REASON_TOO_LONG);
  });

  it('가운데 제어 · 서식 문자 · 줄 구분자는 막는다', () => {
    expect(decisionReasonError('확인\t함')).toBe(REASON_INVALID_CHARACTER);
    expect(decisionReasonError('확인​함')).toBe(REASON_INVALID_CHARACTER);
    expect(decisionReasonError('확인 함')).toBe(REASON_INVALID_CHARACTER);
  });
});

describe('decisionFailure', () => {
  it('403 은 공통 403 안내, 쓰기 401 은 입력을 지키는 확인 단계 전체 문구다', () => {
    expect(decisionFailure(apiError('forbidden', 403, 'SECURITY_005'))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
    expect(decisionFailure(apiError('unauthorized', 401, null))).toEqual({
      kind: 'form',
      message: DECISION_SESSION_EXPIRED,
    });
  });

  it.each(['ORDER_170', 'ORDER_148', 'ORDER_151'])(
    '사유 검증 %s 는 서버 문구를 사유 칸에 두고 다시 읽지 않는다',
    (code) => {
      expect(decisionFailure(apiError('validation', 400, code, '사유 문구'))).toEqual({
        kind: 'reason',
        message: '사유 문구',
      });
    },
  );

  it.each([
    ['ORDER_037', 409, 'conflict'],
    ['ORDER_041', 409, 'conflict'],
    ['ORDER_169', 400, 'validation'],
    ['ORDER_032', 404, 'notFound'],
    ['ORDER_040', 503, 'unavailable'],
  ] as const)('%s 는 서버 문구를 두고 상세를 다시 읽는다', (code, status, kind) => {
    expect(decisionFailure(apiError(kind, status, code, '서버 문구'))).toEqual({
      kind: 'inline',
      message: '서버 문구',
      reload: true,
    });
  });

  it.each([
    ['ORDER_052', 409, 'conflict', CANCELLATION_REJECT_ALREADY_REFUNDED],
    ['ORDER_053', 409, 'conflict', CANCELLATION_REJECT_NOT_VERIFIED],
  ] as const)(
    '취소 거절의 결제사 확인 실패 %s 는 이 화면의 업무 문구이고 다시 읽지 않는다(원시 코드 · 서버 문구 비노출)',
    (code, status, kind, message) => {
      const failure = decisionFailure(apiError(kind, status, code, '서버 원문 ORDER_052'));
      expect(failure).toEqual({ kind: 'inline', message, reload: false });
      expect(message).not.toMatch(/ORDER_\d+/);
    },
  );

  it("취소 거절의 078 은 서버 안내를 두고 '환불 없음' 수동 확정 폼을 연다(다시 읽지 않는다)", () => {
    const cause = apiError('conflict', 409, 'ORDER_078', '서버 안내');
    expect(decisionFailure(cause, 'cancellationRejection')).toEqual({
      kind: 'inline',
      message: '서버 안내',
      reload: false,
      openNoRefund: true,
    });
    expect(decisionFailure(cause, 'refundConfirmation')).not.toHaveProperty('openNoRefund');
  });

  it('이미 환불됐거나 확인할 수 없으면 결제 내역을 확인하도록 안내한다', () => {
    expect(CANCELLATION_REJECT_ALREADY_REFUNDED).toContain('환불 완료로 확정');
    expect(CANCELLATION_REJECT_ALREADY_REFUNDED).toContain('결제사 관리 화면');
    expect(CANCELLATION_REJECT_NOT_VERIFIED).toContain('결제사 관리 화면과 송금 내역');
  });

  it('ORDER_054는 원시 오류 대신 상세 재조회와 같은 버전에서의 수동 재시도를 확인한다', () => {
    expect(decisionFailure(apiError('unavailable', 503, 'ORDER_054', '서버 원문'))).toEqual({
      kind: 'inline',
      message: CANCELLATION_REJECT_UNAVAILABLE,
      reload: true,
      retryRejectionIfUnchanged: true,
    });
    expect(CANCELLATION_REJECT_UNAVAILABLE).toContain('클레임 상세');
  });

  it.each([
    apiError('unknownOutcome', 504, null),
    apiError('network', null, null),
    apiError('conflict', 409, 'ORDER_037', '서버 문구'),
    apiError('server', 500, 'COMMON_500', '서버 문구'),
  ])('취소 거절의 불명확한 응답은 상세의 현재 상태와 결정을 안내한다', (failure) => {
    expect(decisionFailure(failure, 'cancellationRejection')).toEqual({
      kind: 'inline',
      message: CANCELLATION_REJECT_UNKNOWN,
      reload: true,
    });
  });

  it('결과 모름 · 연결 끊김 · 알 수 없는 실패는 다시 읽어 실제 상태를 보인다', () => {
    expect(decisionFailure(apiError('unknownOutcome', 504, null))).toEqual({
      kind: 'inline',
      message: DECISION_UNKNOWN,
      reload: true,
    });
    expect(decisionFailure(apiError('network', null, null))).toEqual({
      kind: 'inline',
      message: DECISION_UNKNOWN,
      reload: true,
    });
    expect(decisionFailure(new Error('boom'))).toEqual({
      kind: 'inline',
      message: DECISION_FAILED,
      reload: true,
    });
    expect(decisionFailure(apiError('server', 500, 'COMMON_500', '서버'))).toEqual({
      kind: 'inline',
      message: DECISION_FAILED,
      reload: true,
    });
  });

  it.each([apiError('unknownOutcome', 504, null), apiError('network', null, null)])(
    '근거를 보낸 환불 확정의 결과 모름에만 같은 근거로 다시 확정하라고 덧붙인다(#879)',
    (cause) => {
      expect(decisionFailure(cause, 'refundConfirmation', true)).toEqual({
        kind: 'inline',
        message: `${DECISION_UNKNOWN} 다시 확정할 때는 같은 환불일 · 이체 확인번호를 쓰세요.`,
        reload: true,
      });
      expect(decisionFailure(cause, 'refundConfirmation')).toMatchObject({
        message: DECISION_UNKNOWN,
      });
      expect(decisionFailure(cause, 'completion')).toMatchObject({ message: DECISION_UNKNOWN });
    },
  );

  it('그 밖의 4xx 코드는 서버 문구를 두고 다시 읽는다', () => {
    expect(decisionFailure(apiError('validation', 400, 'ORDER_166', '아이디'))).toEqual({
      kind: 'inline',
      message: '아이디',
      reload: true,
    });
  });
});
