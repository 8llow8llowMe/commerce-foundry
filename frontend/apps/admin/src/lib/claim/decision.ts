import { ApiError } from '@cf/api-client';
import { accessDeniedOf } from '@/lib/api-errors';
import {
  REFUND_EVIDENCE_CODES,
  REFUND_EVIDENCE_SAME_ON_RETRY,
  type RefundEvidenceField,
} from './refund-evidence';
import {
  adminClaimCancellationRejectionPath,
  adminClaimCompletionPath,
  adminClaimRefundConfirmationPath,
  type ClaimDetail,
} from './types';

/**
 * 결제 후 취소 · 승인된 반품의 운영자 결정(#30 · BE #17 A3 · A4 · B2b · PR #696) — 수동 환불 확정 · 재고 복원 없이 종결 · 결제 후 취소 거절(#816).
 * 취소 거절이 409 `ORDER_078` 이면 '환불 없음' 수동 확정(#795, `no-refund.ts`)으로 잇는다.
 * 수동 확정은 결제 기록에서 외부 환불을 확인한 뒤 클레임과 주문을 정리한다. 서버가 필요에 따라 재고 복원을 이어 간다.
 * 수동 환불 확정 본문에는 `channel`도 필수다. 결제사 밖 환불의 근거(`refund-evidence.ts`, #879)는 선택이다.
 * 중복 확정은 주문의 버전 검증과 기존 결제 기록 재사용으로 제어한다.
 * 할 수 있는지의 정본은 서버 플래그(`refundConfirmable` · `completable` · `cancellationRejectable`)와 권한(`SETTLEMENT_MANAGE`, 대표만)이다.
 */
export type DecisionKind = 'refundConfirmation' | 'completion' | 'cancellationRejection';

/** 서버 `ClaimDecisionRequest.reason` `@Size(max = 200)` — Java `String#length` 와 같은 UTF-16 길이다 */
export const DECISION_REASON_MAX = 200;

export const DECISION_LABEL: Record<DecisionKind, string> = {
  refundConfirmation: '환불 완료로 확정',
  completion: '재고 복원 없이 종결',
  cancellationRejection: '취소 거절',
};

const DECISION_PATH: Record<DecisionKind, (claimId: string) => string> = {
  refundConfirmation: adminClaimRefundConfirmationPath,
  completion: adminClaimCompletionPath,
  cancellationRejection: adminClaimCancellationRejectionPath,
};

export const decisionPath = (kind: DecisionKind, claimId: string) => DECISION_PATH[kind](claimId);

/**
 * 지금 보일 결정 버튼. 유형은 보지 않고 서버 플래그가 true 일 때만이다 — 서버는 승인 전 · 거절된 반품, 반품의 `ORDER_STATUS_MISMATCH` 에 플래그를 주지 않는다.
 * `canSettle` 이 false(대표가 아님)면 하나도 보이지 않는다. 역할을 모르면(null) 숨기지 않는다 — 서버 403 안내에 맡긴다.
 */
export function decisionActions(claim: ClaimDetail, canSettle: boolean | null): DecisionKind[] {
  if (canSettle === false) return [];
  const actions: DecisionKind[] = [];
  if (claim.recovery.refundConfirmable) actions.push('refundConfirmation');
  if (claim.recovery.cancellationRejectable) actions.push('cancellationRejection');
  if (claim.recovery.completable) actions.push('completion');
  return actions;
}

/**
 * 결제사가 거절한 환불 실패에서는 확정과 취소 거절이 함께 열린다 — 어느 쪽인지는 서버가 정하지 않고 운영자가 결제 확인 화면을 보고 고른다.
 * 두 버튼이 같이 보일 때만 이 안내를 둔다.
 */
export const DECISION_CHOICE_HINT =
  '결제사 관리 화면과 송금 내역에서 이 건의 환불 여부를 확인한 뒤 고르세요. 환불됐다면 "환불 완료로 확정", 환불되지 않았다면 "취소 거절" 입니다.';

export const showsDecisionChoiceHint = (actions: DecisionKind[]) =>
  actions.includes('refundConfirmation') && actions.includes('cancellationRejection');

/**
 * 서버는 할 수 있다고 보지만 이 운영자에게는 권한이 없는가 — 버튼 대신 "대표 관리자만" 안내를 둔다.
 * 역할을 모르면(null) 버튼을 그대로 보이므로 false 다.
 */
export function decisionNeedsOwner(claim: ClaimDetail, canSettle: boolean | null): boolean {
  return (
    canSettle === false &&
    (claim.recovery.refundConfirmable ||
      claim.recovery.completable ||
      claim.recovery.cancellationRejectable)
  );
}

export const DECISION_OWNER_ONLY =
  '환불 완료 확정 · 재고 복원 없이 종결 · 취소 거절은 대표 관리자만 할 수 있습니다. 필요하면 대표 관리자에게 요청해 주세요.';

/** 400 `ORDER_170` 과 같은 뜻 — 브라우저 검사는 미리 알려 줄 뿐이고 정본은 서버다 */
export const REFUND_CHANNEL_REQUIRED = '실제로 환불한 경로를 선택해 주세요.';
export const REFUND_CONFIRMATION_CHECK_UNAVAILABLE =
  '환불 완료를 확정하지 못했습니다. 결제 쪽에 이미 기록됐을 수 있으니 잠시 뒤 같은 경로와 사유로 확정을 다시 시도해 주세요. 환불일과 이체 확인번호를 적었다면 그대로 두세요.';
export const REFUND_CONFIRMATION_REVIEW =
  '먼저 기록된 환불 경로가 선택한 경로와 다릅니다. 중복 환불 여부를 결제사와 송금 내역에서 확인해 주세요.';

export const REASON_REQUIRED = '처리 사유를 적어 주세요.';
export const REASON_TOO_LONG = `처리 사유는 ${DECISION_REASON_MAX}자 이하로 적어 주세요.`;
export const REASON_INVALID_CHARACTER =
  '처리 사유에는 줄바꿈 · 탭 같은 제어 문자나 보이지 않는 서식 문자를 쓸 수 없습니다.';

/** 서버 `ClaimDecisionRequest` 의 금지 문자(Cc · Cs · Cf · Zl · Zp) — 400 `ORDER_151` */
const FORBIDDEN_CHARACTER = /[\p{Cc}\p{Cs}\p{Cf}\p{Zl}\p{Zp}]/u;

/**
 * 보낼 사유. 앞뒤 공백을 뺀다 — JS `trim` 은 전각 공백(U+3000) · 줄 구분자처럼 서버가 "비었음"(`ORDER_170`)으로 보는 유니코드 공백을
 * 모두 빼므로 공백만인 사유는 여기서 빈 값이 된다(NBSP 처럼 서버가 받는 문자도 빼지만, 그 문자만인 사유는 근거가 아니라 막아도 된다).
 */
export const normalizeDecisionReason = (reason: string) => reason.trim();

/** 보내기 전 확인. 문제가 없으면 null — 서버가 다시 검사한다 */
export function decisionReasonError(reason: string): string | null {
  const value = normalizeDecisionReason(reason);
  if (value === '') return REASON_REQUIRED;
  if (value.length > DECISION_REASON_MAX) return REASON_TOO_LONG;
  if (FORBIDDEN_CHARACTER.test(value)) return REASON_INVALID_CHARACTER;
  return null;
}

export const DECISION_DONE: Record<DecisionKind, string> = {
  refundConfirmation:
    '환불 완료로 기록했습니다. 재고 복원이 필요하면 이어서 진행되니 아래 상태 · 처리 상황을 확인해 주세요.',
  completion: '재고 복원 없이 완료로 닫았습니다.',
  cancellationRejection:
    '취소를 거절했습니다. 주문은 취소 요청 전 상태로 돌아갔고 환불 · 재고 복원은 하지 않았습니다.',
};
export const DECISION_FAILED = '처리하지 못했습니다. 최신 처리 상황을 확인해 주세요.';
export const DECISION_UNKNOWN = '처리 결과를 확인하지 못했습니다. 최신 처리 상황을 확인해 주세요.';
/**
 * 쓰기 401 — 입력한 사유를 지키려고 로그인 화면으로 보내지 않는다(`SESSION_EXPIRED_ON_SAVE` 와 같은 규칙).
 * 401 은 서버가 처리하지 않은 요청이라 다시 로그인한 뒤 다시 눌러도 안전하다.
 */
export const DECISION_SESSION_EXPIRED =
  '로그인이 만료되어 처리하지 못했습니다. 입력한 사유는 그대로 두었습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 눌러 주세요.';

/** 사유 칸에 붙이는 서버 거절 — 확인 단계를 열어 둔 채 고쳐 다시 보내게 한다. 주문 정리(`order-settlement.ts`)도 같은 코드를 쓴다 */
export const REASON_CODES = new Set([
  /** 사유 없음 · 유니코드 공백만 */
  'ORDER_170',
  /** 200자 초과 */
  'ORDER_148',
  /** 제어 · 서식 문자 */
  'ORDER_151',
]);

/** 서버 문구를 그대로 두고 상세를 다시 읽는 거절 — 서버 상태가 화면과 다를 수 있다 */
const RELOAD_CODES = new Set([
  /** 버전 불일치 · 동시 변경 · 더블클릭 — 다시 읽은 상태 · 마지막 결정으로 이미 처리됐는지 본다 */
  'ORDER_037',
  /** 지금 상태에서 할 수 없음(주문 상태 · 다시 시도 기한 안 등) — 다시 읽어 다시 시도할 수 있으면 그 버튼이 보인다 */
  'ORDER_041',
  /** expectedVersion 형식 — 화면 버전이 낡았다 */
  'ORDER_169',
  /** 없는 접수 */
  'ORDER_032',
  /** 자동 처리(스케줄러) 꺼짐 503 — 시스템 설정 문제지만 확정이 반영됐는지 다시 읽어 보인다 */
  'ORDER_040',
]);

/**
 * 이미 환불되었거나 무환불을 확인할 수 없는 경우에는 결제사 관리 화면과 송금 내역으로 안내한다.
 * 확인 장애 뒤에는 상세를 다시 읽어 같은 요청을 다시 보낼 수 있는지 확인한다.
 */
export const CANCELLATION_REJECT_ALREADY_REFUNDED =
  '이미 환불된 건이라 취소를 거절할 수 없습니다. 결제사 관리 화면이나 송금 내역에서 확인하고, "환불 완료로 확정"이 표시되면 이 클레임에 반영해 주세요.';
export const CANCELLATION_REJECT_NOT_VERIFIED =
  '환불이 없었음을 확인하지 못해 취소를 거절할 수 없습니다. 결제사 관리 화면과 송금 내역에서 환불 여부를 확인해 주세요.';
export const CANCELLATION_REJECT_UNAVAILABLE =
  '결제 확인을 마치지 못했습니다. 다시 시도하기 전에 클레임 상세의 처리 상태와 마지막 운영자 결정을 확인해 주세요.';
export const CANCELLATION_REJECT_UNKNOWN =
  '취소 거절 결과를 확인하지 못했습니다. 클레임 상세의 처리 상태와 마지막 운영자 결정을 확인해 주세요.';
export const CANCELLATION_REJECT_RECORDED = '취소 거절이 이미 기록됐습니다.';
export const CANCELLATION_REJECT_CAN_RETRY =
  '최신 상세에서 환불 실패 상태와 버전이 그대로입니다. 환불 내역을 다시 확인한 뒤 같은 사유로 취소 거절을 다시 요청할 수 있습니다. 서버가 거절 조건을 다시 확인합니다.';

export function cancellationRejectionRecorded(claim: ClaimDetail): boolean {
  if (claim.type.code !== 'CANCELLATION' || claim.status.code !== 'REJECTED') return false;
  return claim.decisionHistory?.length
    ? claim.decisionHistory.some(({ kind }) => kind === 'CANCELLATION_REJECTION')
    : Boolean(claim.recovery.lastDecision);
}

const PAYMENT_CHECK_MESSAGES: Record<string, string> = {
  ORDER_052: CANCELLATION_REJECT_ALREADY_REFUNDED,
  ORDER_053: CANCELLATION_REJECT_NOT_VERIFIED,
};

export type DecisionFailure =
  /** 403 — 공통 403 안내(`AccessNotice`). 확인 단계는 닫는다 */
  | { kind: 'access'; denied: 'forbidden' }
  /** 사유 칸 오류 — 확인 단계와 입력을 그대로 두고 칸 아래에 보인다 */
  | { kind: 'reason'; message: string }
  | { kind: 'channel'; message: string }
  /** 결제사 밖 환불의 근거 칸 오류(400 `ORDER_180` · `181`) — 확인 단계와 입력을 그대로 둔다 */
  | { kind: 'evidence'; field: RefundEvidenceField; message: string }
  /** 쓰기 401 — 확인 단계와 입력을 그대로 두고 확인 단계 전체 오류로 보인다(사유가 틀린 것이 아니다) */
  | { kind: 'form'; message: string }
  /**
   * 칸 밖에 붙이는 결과 문구. 확인 단계는 닫는다. `reload` 면 상세를 다시 읽는다.
   * `openNoRefund` 면 '환불 없음' 수동 확정 폼을 연다(취소 거절의 409 `ORDER_078`, #795)
   */
  | {
      kind: 'inline';
      message: string;
      reload: boolean;
      retryRejectionIfUnchanged?: true;
      openNoRefund?: true;
    };

/**
 * 확정 · 종결 실패 → 화면 처리. 결과 모름(502 · 504)과 알 수 없는 실패는 상세를 다시 읽어 실제 상태를 보인다.
 * `sentEvidence` 는 환불 확정에 결제사 밖 환불의 근거(#879)를 실었는가다 — 결과 모름 문구에 같은 근거로 다시 확정하라는 안내를 더한다
 */
export function decisionFailure(
  cause: unknown,
  decision?: DecisionKind,
  sentEvidence = false,
): DecisionFailure {
  const cancellation = decision === 'cancellationRejection';
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { kind: 'form', message: DECISION_SESSION_EXPIRED };
  if (denied === 'forbidden') return { kind: 'access', denied };
  if (!(cause instanceof ApiError))
    return {
      kind: 'inline',
      message: cancellation ? CANCELLATION_REJECT_UNKNOWN : DECISION_FAILED,
      reload: true,
    };
  if (cause.code === 'ORDER_175' || cause.fieldErrors.some((error) => error.field === 'channel'))
    return { kind: 'channel', message: REFUND_CHANNEL_REQUIRED };
  const evidenceField = cause.code ? REFUND_EVIDENCE_CODES[cause.code] : undefined;
  if (evidenceField) return { kind: 'evidence', field: evidenceField, message: cause.message };
  if (cause.code === 'ORDER_062') return { kind: 'form', message: cause.message };
  if (cause.code === 'ORDER_063')
    return { kind: 'form', message: REFUND_CONFIRMATION_CHECK_UNAVAILABLE };
  // 연결 끊김도 서버가 처리했는지 모른다 — 결과 모름과 같이 다시 읽어 보인다
  if (
    cause.kind === 'unknownOutcome' ||
    cause.kind === 'network' ||
    (cancellation && cause.code === 'ORDER_037')
  )
    return {
      kind: 'inline',
      message: cancellation
        ? CANCELLATION_REJECT_UNKNOWN
        : sentEvidence
          ? `${DECISION_UNKNOWN} ${REFUND_EVIDENCE_SAME_ON_RETRY}`
          : DECISION_UNKNOWN,
      reload: true,
    };
  if (cause.code === 'ORDER_054')
    return {
      kind: 'inline',
      message: CANCELLATION_REJECT_UNAVAILABLE,
      reload: true,
      retryRejectionIfUnchanged: true,
    };
  // 결제사 조회로 확인할 수 없는 결제 — 서버 문구가 다음 할 일('환불 없음' 수동 확정)을 안내한다. 아무것도 바뀌지 않아 다시 읽지 않는다.
  // 기능이 꺼져 있으면 서버는 이 코드 대신 `ORDER_053` 을 준다
  if (cancellation && cause.code === 'ORDER_078')
    return { kind: 'inline', message: cause.message, reload: false, openNoRefund: true };
  const paymentCheck = cause.code ? PAYMENT_CHECK_MESSAGES[cause.code] : undefined;
  if (paymentCheck) return { kind: 'inline', message: paymentCheck, reload: false };
  if (cause.code && REASON_CODES.has(cause.code)) return { kind: 'reason', message: cause.message };
  if (cause.code && RELOAD_CODES.has(cause.code))
    return { kind: 'inline', message: cause.message, reload: true };
  if (cause.status !== null && cause.status >= 400 && cause.status < 500 && cause.code)
    return { kind: 'inline', message: cause.message, reload: true };
  return {
    kind: 'inline',
    message: cancellation ? CANCELLATION_REJECT_UNKNOWN : DECISION_FAILED,
    reload: true,
  };
}
