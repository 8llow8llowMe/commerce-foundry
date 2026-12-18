import { ApiError } from '@cf/api-client';
import { accessDeniedOf } from '@/lib/api-errors';
import { CANCELLATION_REJECT_ALREADY_REFUNDED } from './decision';
import type { ClaimDetail } from './types';

/**
 * '환불 없음' 수동 확정(#795 · BE PR #1779) — `POST /api/v1/admin/claims/{claimId}/no-refund-confirmation`.
 * 일반 취소 거절이 409 `ORDER_078`(결제사 조회로 무환불을 확인할 수 없는 결제)로 안내한 접수를, 대표가 결제사 관리자 화면에서 확인한 근거로 거절한다.
 * 서버는 결제 쪽에 되돌릴 수 없는 '환불 없음' 봉인을 먼저 하고, 확정된 경우에만 일반 취소 거절과 같은 기록을 남긴다.
 *
 * 메모(`reason`)는 다듬지 않고 그대로 보낸다 — 결제 쪽이 같은 클레임의 재요청을 처음 메모와 글자 단위로 대조한다.
 * 결과를 모르는 실패(503 `ORDER_080` · 409 `ORDER_037` · 500 · 결과 모름) 뒤에는 보낸 메모를 클레임별로 남겨 다시 채운다.
 */
export const NO_REFUND_LABEL = "'환불 없음'으로 확정";
export const NO_REFUND_EVIDENCE_SOURCE = 'PG_CONSOLE';
export const NO_REFUND_EVIDENCE_LABEL = '결제사 관리자 화면';

/** 서버 `ClaimNoRefundConfirmationRequest.MEMO_MAX_LENGTH` — Java `String#length` 와 같은 UTF-16 길이다 */
export const NO_REFUND_MEMO_MAX = 200;

export const NO_REFUND_MEMO_REQUIRED = '확인 메모를 적어 주세요.';
export const NO_REFUND_MEMO_TOO_LONG = `확인 메모는 ${NO_REFUND_MEMO_MAX}자 이하로 적어 주세요.`;
export const NO_REFUND_MEMO_INVALID_CHARACTER =
  '확인 메모에는 줄바꿈 · 탭 같은 제어 문자나 보이지 않는 서식 문자를 쓸 수 없습니다.';
export const NO_REFUND_ACK_REQUIRED =
  '되돌릴 수 없다는 것과 확정 뒤 이 결제를 결제사 관리자 화면에서 환불하지 않는다는 것을 확인해 주세요.';

export const NO_REFUND_DONE =
  "'환불 없음'으로 확정해 취소를 거절했습니다. 주문은 취소 요청 전 상태로 돌아갔고 환불 · 재고 복원은 하지 않았습니다. 이 결제는 결제사 관리자 화면에서 환불하지 마세요.";
export const NO_REFUND_CHECK_UNAVAILABLE =
  '결과를 확인하지 못했습니다. 결제 쪽에는 기록됐을 수 있으니 메모를 바꾸지 말고 같은 내용으로 잠시 뒤 다시 시도해 주세요.';
export const NO_REFUND_DISABLED =
  "'환불 없음' 수동 확정을 지금 사용할 수 없습니다. 시스템 관리자에게 확인해 주세요.";
export const NO_REFUND_UNKNOWN =
  "'환불 없음' 확정 결과를 확인하지 못했습니다. 최신 상세를 다시 읽었습니다. 아직 거절되지 않았다면 메모를 바꾸지 말고 같은 내용으로 다시 확정해 주세요.";
export const NO_REFUND_SESSION_EXPIRED =
  '로그인이 만료되어 처리하지 못했습니다. 입력한 메모는 그대로 두었습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 눌러 주세요.';
/** 보낸 메모가 남아 있을 때 폼 위에 두는 안내 */
export const NO_REFUND_RETRY_SAME_MEMO =
  '직전 요청의 결과를 확인하지 못했습니다. 결제 쪽에는 기록됐을 수 있으니 메모를 한 글자도(앞뒤 공백 포함) 바꾸지 말고 그대로 다시 확정하세요.';
/** 보낸 메모가 남아 있는데 칸이 다를 때 — 확정을 막는다(메모가 다르면 결제 쪽 기록과 달라 `ORDER_079` 가 된다) */
export const NO_REFUND_MEMO_CHANGED =
  '보낸 메모와 다릅니다. 결제 쪽에는 처음 보낸 메모가 기록됐을 수 있어 같은 메모로만 다시 확정할 수 있습니다. "보낸 메모로 되돌리기"를 눌러 주세요.';

/** 서버 메모 패턴과 같다 — 제어(Cc) · 대리(Cs) · 서식(Cf) 문자, 줄 · 문단 구분자(Zl · Zp). 400 `ORDER_151` */
const FORBIDDEN_CHARACTER = /[\p{Cc}\p{Cs}\p{Cf}\p{Zl}\p{Zp}]/u;

/**
 * 보내기 전 확인. 문제가 없으면 null — 서버가 다시 검사한다.
 * 다듬지 않고 보내므로 길이 · 금지 문자는 원문으로 본다. 비었음만 공백을 빼고 본다(서버 `ORDER_170`).
 */
export function noRefundMemoError(memo: string): string | null {
  if (memo.trim() === '') return NO_REFUND_MEMO_REQUIRED;
  if (memo.length > NO_REFUND_MEMO_MAX) return NO_REFUND_MEMO_TOO_LONG;
  if (FORBIDDEN_CHARACTER.test(memo)) return NO_REFUND_MEMO_INVALID_CHARACTER;
  return null;
}

/** 요청 본문 — 메모는 원문 그대로, 출처는 고정, 실행자 칸은 없다(서버가 로그인 관리자로 정한다) */
export const noRefundBody = (expectedVersion: number, memo: string) => ({
  expectedVersion,
  reason: memo,
  evidenceSource: NO_REFUND_EVIDENCE_SOURCE,
  irreversibleAcknowledged: true as const,
});

/**
 * 폼을 그릴지. 대표(역할을 모르면 서버 403 에 맡긴다)이고, 서버가 아직 거절할 수 있는 결제 후 취소이며,
 * 이 화면에서 `ORDER_078` 을 받았거나 결과를 모르는 채 보낸 메모가 남아 있을 때다.
 */
export function showsNoRefundConfirmation(
  claim: ClaimDetail,
  canSettle: boolean | null,
  unlocked: boolean,
): boolean {
  if (canSettle === false) return false;
  if (claim.type.code !== 'CANCELLATION' || !claim.recovery.cancellationRejectable) return false;
  return unlocked || readSentNoRefundMemo(claim.claimId) !== null;
}

const STORAGE_PREFIX = 'cf.claim.no-refund-memo.';
/** 저장소를 못 쓸 때(차단 · 사생활 보호 모드)의 대신 — 이 탭이 열린 동안만 남는다 */
const memoryMemos = new Map<string, string>();

function storage(): Storage | null {
  try {
    return typeof window === 'undefined' ? null : window.sessionStorage;
  } catch {
    return null;
  }
}

/**
 * 결과를 모르는 채 보낸 메모. 이 탭의 sessionStorage 에 클레임별로 두어 상세 다시 읽기 · 새로고침에도 남긴다(BE api-design-guide §2-16 #795).
 * 메모에는 고객 개인정보 · 계좌번호 · 결제키를 적지 않는 규칙이라 다른 값은 두지 않는다.
 */
export function readSentNoRefundMemo(claimId: string): string | null {
  try {
    const stored = storage()?.getItem(STORAGE_PREFIX + claimId);
    if (stored !== null && stored !== undefined) return stored;
  } catch {
    // 저장소를 못 읽으면 메모리 값으로
  }
  return memoryMemos.get(claimId) ?? null;
}

/**
 * 결과를 모르는 채 보낸 메모를 남긴다. 이미 남은 메모가 있으면 덮지 않는다 — 결제 쪽에 기록됐을 수 있는 것은 처음 메모다.
 * 화면은 남은 메모와 다른 메모로는 보내지 않는다.
 */
export function saveSentNoRefundMemo(claimId: string, memo: string) {
  if (readSentNoRefundMemo(claimId) !== null) return;
  memoryMemos.set(claimId, memo);
  try {
    storage()?.setItem(STORAGE_PREFIX + claimId, memo);
  } catch {
    // 메모리 값만 남긴다
  }
}

export function clearSentNoRefundMemo(claimId: string) {
  memoryMemos.delete(claimId);
  try {
    storage()?.removeItem(STORAGE_PREFIX + claimId);
  } catch {
    // 지울 것이 없다
  }
}

/** 메모 칸에 붙이는 서버 거절 — 사유 없음 · 200자 초과 · 금지 문자 */
const MEMO_CODES = new Set(['ORDER_170', 'ORDER_148', 'ORDER_151']);

export type NoRefundFailure =
  /** 403 — 공통 403 안내. 폼은 그대로 둔다 */
  | { kind: 'access' }
  /** 메모 칸 오류 */
  | { kind: 'memo'; message: string }
  /** 되돌릴 수 없음 확인 칸 오류(`ORDER_179`) */
  | { kind: 'acknowledge'; message: string }
  /** 폼 전체 오류 — 아무것도 바뀌지 않았거나(서버가 거절하지 않음) 다시 로그인할 일이라 폼과 메모를 그대로 둔다. `keepMemo` 면 보낸 메모를 남긴다 */
  | { kind: 'form'; message: string; keepMemo: boolean }
  /**
   * 결정 칸의 결과 문구. `reload` 면 상세를 다시 읽고, `keepMemo` 면 보낸 메모를 남긴다(결과를 모른다).
   * `close` 면 이 폼을 닫는다(이미 환불된 건 — '환불 없음' 대상이 아니다)
   */
  | { kind: 'notice'; message: string; reload: boolean; keepMemo: boolean; close?: true };

/** 실패 → 화면 처리 */
export function noRefundFailure(cause: unknown): NoRefundFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized')
    return { kind: 'form', message: NO_REFUND_SESSION_EXPIRED, keepMemo: false };
  if (denied === 'forbidden') return { kind: 'access' };
  if (!(cause instanceof ApiError))
    return { kind: 'notice', message: NO_REFUND_UNKNOWN, reload: true, keepMemo: true };
  const code = cause.code;
  if (code && MEMO_CODES.has(code)) return { kind: 'memo', message: cause.message };
  if (code === 'ORDER_179') return { kind: 'acknowledge', message: cause.message };
  if (code === 'ORDER_178') return { kind: 'form', message: cause.message, keepMemo: false };
  // 결제 쪽에는 봉인됐을 수 있다 — 같은 메모로 다시 보내야 수렴한다
  if (code === 'ORDER_080')
    return { kind: 'form', message: NO_REFUND_CHECK_UNAVAILABLE, keepMemo: true };
  if (code === 'ORDER_081') return { kind: 'form', message: NO_REFUND_DISABLED, keepMemo: false };
  // 서버 문구가 할 일을 안내한다(환불 진행 중 · 일반 거절 대상 · 결제 쪽 기록과 다름 · 시스템 관리자 확인)
  if (code === 'ORDER_079') return { kind: 'form', message: cause.message, keepMemo: false };
  if (code === 'ORDER_052')
    return {
      kind: 'notice',
      message: CANCELLATION_REJECT_ALREADY_REFUNDED,
      reload: false,
      keepMemo: false,
      close: true,
    };
  // 버전 충돌 · 겹친 저장은 봉인 뒤 거절 기록이 겹친 것일 수 있다 — 결과 모름과 같이 다룬다
  if (code === 'ORDER_037')
    return { kind: 'notice', message: NO_REFUND_UNKNOWN, reload: true, keepMemo: true };
  if (cause.status !== null && cause.status >= 400 && cause.status < 500 && code)
    return { kind: 'notice', message: cause.message, reload: true, keepMemo: false };
  // 500(봉인 뒤 거절 기록 실패가 여기로 온다) · 결과 모름 · 연결 끊김
  return { kind: 'notice', message: NO_REFUND_UNKNOWN, reload: true, keepMemo: true };
}
