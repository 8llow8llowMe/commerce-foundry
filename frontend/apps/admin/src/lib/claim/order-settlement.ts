import { ApiError } from '@cf/api-client';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { DECISION_SESSION_EXPIRED, normalizeDecisionReason, REASON_CODES } from './decision';
import type { ClaimDetail, ClaimOrderSettlementPreview } from './types';

/**
 * 어드민 클레임 주문 정리(#695 PR-3 · 반품 PR-4, `GET` · `POST /api/v1/admin/claims/{claimId}/order-settlement`, 대표만).
 * 환불은 기록됐는데 주문 상태가 맞지 않아 멈춘 결제 후 취소 · 승인된 반품(`recovery.situation` `ORDER_STATUS_MISMATCH`)을 사유와 함께 정리한다.
 * 결제사에 환불을 다시 요청하지 않는다. 미리보기는 표시용이고 실행이 잠근 뒤 같은 판정을 다시 한다 — 본문은 미리보기 값을 그대로 보낸다.
 * 막힌 이유는 `blocker` 로만 본다(`refundCheck.matched` 로 판단하지 않는다, api-design-guide 어드민 클레임 절).
 */

export const ORDER_SETTLEMENT_SITUATION = 'ORDER_STATUS_MISMATCH';
/** 상세 `decisionHistory[].kind` 의 주문 정리 */
export const ORDER_SETTLEMENT_DECISION_KIND = 'ORDER_SETTLEMENT';

export const ORDER_SETTLEMENT_LABEL = '주문 정리';
export const ORDER_SETTLEMENT_OWNER_ONLY =
  '주문 정리는 대표 관리자만 할 수 있습니다. 필요하면 대표 관리자에게 요청해 주세요.';
export const ORDER_SETTLEMENT_NO_PG_REFUND =
  '결제사에 환불을 요청하지 않습니다 — 결제 관리 화면에서 환불을 확인한 뒤 누르세요.';
/** 돈 대조가 맞지 않거나 계산할 수 없지만 막힌 이유가 없을 때의 보조 문구 — 막힌 이유는 `blocker` 로만 본다 */
export const ORDER_SETTLEMENT_MATCH_UNCONFIRMED =
  '막힌 이유가 없으면 정리할 수 있습니다. 결제 관리 화면에서 금액을 확인하세요.';

/**
 * 문구에 쓰는 클레임 유형 이름 — 취소 · 반품 클레임이 같은 칸을 쓴다. 모르는 유형은 "클레임" 으로 둔다.
 * 서버 `type.name`(예: "결제 후 취소")은 문장에 넣기 길어 code 로 고른다
 */
export function orderSettlementSubject(claim: Pick<ClaimDetail, 'type'>): string {
  switch (claim.type.code) {
    case 'CANCELLATION':
      return '취소';
    case 'RETURN':
      return '반품';
    default:
      return '클레임';
  }
}

/** 목적격 조사 — 받침이 있으면 "을", 없으면 "를"(취소를 · 반품을 · 클레임을) */
const objectParticle = (word: string) => {
  const last = word.charCodeAt(word.length - 1) - 0xac00;
  return last >= 0 && last < 11172 && last % 28 !== 0 ? '을' : '를';
};

/** 칸 머리 설명 — 유형에 맞춘다 */
export const orderSettlementIntro = (subject: string) =>
  `환불은 기록됐지만 주문 상태가 맞지 않아 멈춘 ${subject}${objectParticle(subject)} 정리합니다.`;

/** 재고 복원 행 · 확인 단계 문구 — `restoresStock`(서버 판정)만 따른다. 정리 방법으로 짐작하지 않는다 */
export const orderSettlementRestockLabel = (subject: string, restoresStock: boolean) =>
  restoresStock ? `이 ${subject}의 수량을 재고로 되돌립니다` : '재고를 되돌리지 않습니다';
export const orderSettlementRestockConfirm = (subject: string, restoresStock: boolean) =>
  restoresStock
    ? `정리하면 이 ${subject}의 수량을 재고로 되돌립니다. 재고를 손으로 조정했거나 보정한 건이면 정리하지 마세요 — 재고가 두 번 늘어납니다.`
    : '재고는 되돌리지 않습니다.';

/** 정리 방법이 정해지지 않은 미리보기(막힌 판정)의 재고 복원 행 — 서버의 `restoresStock` 은 이때 늘 false 라 따르지 않는다 */
export const ORDER_SETTLEMENT_RESTOCK_UNDECIDED = '정리 방법이 정해지지 않아 판단하지 않았습니다';

/** 일부 반품이라 있어야 할 환불 합을 정하지 않고 상한만 대조해 맞았을 때 "미산정" 대신 보인다 */
export const ORDER_SETTLEMENT_PARTIAL_RETURN_CAP =
  '일부 반품 — 반품 몫은 기록된 환불 합과 반품 차감 합을 더한 값이 결제 총액을 넘지 않는지만 확인했습니다';

/**
 * 있어야 할 환불 합이 없는 이유가 "일부 반품이라 상한만 대조" 인가 — `expectedSettledRefund` null · `returnDeduction` 있음 · `matched` true.
 * 반품 차감이 없으면(반품 없음) null 은 계산할 수 없음(기존 "미산정")이다. 대조가 맞지 않으면 상한을 넘었거나 계산할 수 없다 — "미산정" 그대로다
 */
export function orderSettlementPartialReturnCap({
  expectedSettledRefund,
  returnDeduction,
  matched,
}: ClaimOrderSettlementPreview['refundCheck']): boolean {
  return expectedSettledRefund === null && returnDeduction != null && matched;
}

/**
 * 주문 정리 칸을 어떻게 그릴지. 처리 상황이 `ORDER_STATUS_MISMATCH` 일 때만이다.
 * 대표가 아니면(`canSettle` false) 미리보기 대신 "대표 관리자만" 안내 — 미리보기도 정산 조회(SETTLEMENT_READ)라 부르지 않는다.
 * 역할을 모르면(null) 칸을 그대로 두고 서버 403 안내에 맡긴다(`decisionActions` 와 같은 규칙).
 */
export function orderSettlementPanel(
  claim: ClaimDetail,
  canSettle: boolean | null,
): 'hidden' | 'ownerOnly' | 'panel' {
  if (claim.recovery.situation.code !== ORDER_SETTLEMENT_SITUATION) return 'hidden';
  return canSettle === false ? 'ownerOnly' : 'panel';
}

/** 지금 실행 버튼을 둘 수 있는가 — 서버 판정(`settleable` · `blocker`)과 본문에 실을 값(정리 방법 · 주문 상태)이 모두 있어야 한다 */
export function orderSettlementExecutable(preview: ClaimOrderSettlementPreview): boolean {
  return (
    preview.settleable &&
    preview.blocker === null &&
    preview.action !== null &&
    preview.orderStatus !== null
  );
}

export type OrderSettlementBody = {
  expectedVersion: number;
  expectedOrderStatus: string;
  expectedAction: string;
  reason: string;
};

/** 실행 본문 — 미리보기 값을 그대로 싣는다. 실행할 수 없는 미리보기면 null */
export function orderSettlementBody(
  preview: ClaimOrderSettlementPreview,
  reason: string,
): OrderSettlementBody | null {
  if (!orderSettlementExecutable(preview) || !preview.action || !preview.orderStatus) return null;
  return {
    expectedVersion: preview.version,
    expectedOrderStatus: preview.orderStatus.code,
    expectedAction: preview.action.code,
    reason: normalizeDecisionReason(reason),
  };
}

/** 상세에 남은 주문 정리 결정 수 — 결과를 모를 때 보내기 전과 비교해 이미 기록됐는지 본다(누적 이력이라 개수로 비교한다) */
export const orderSettlementCount = (claim: ClaimDetail) =>
  claim.decisionHistory?.filter(({ kind }) => kind === ORDER_SETTLEMENT_DECISION_KIND).length ?? 0;

export const ORDER_SETTLEMENT_DONE_RESTOCK =
  '주문을 정리했습니다. 재고 복원을 이어서 진행했으니 위 상태 · 처리 상황을 확인해 주세요.';
export const ORDER_SETTLEMENT_DONE = '주문을 정리하고 클레임을 닫았습니다.';
export const ORDER_SETTLEMENT_RECORDED = '주문 정리가 이미 기록됐습니다.';
export const ORDER_SETTLEMENT_UNKNOWN =
  '주문 정리 결과를 확인하지 못했습니다. 최신 처리 상황과 미리보기를 확인한 뒤 다시 판단해 주세요.';

/** 미리보기 읽기 실패 → 화면 처리 */
export type OrderSettlementPreviewFailure =
  { kind: 'access'; denied: AccessDenied } | { kind: 'failed'; message: string };

export function orderSettlementPreviewFailure(cause: unknown): OrderSettlementPreviewFailure {
  const denied = accessDeniedOf(cause);
  if (denied) return { kind: 'access', denied };
  // 없는 클레임 · 형식이 틀린 아이디는 서버 문구를 그대로 보인다
  if (
    cause instanceof ApiError &&
    cause.code &&
    cause.status !== null &&
    cause.status >= 400 &&
    cause.status < 500
  )
    return { kind: 'failed', message: cause.message };
  return { kind: 'failed', message: LOAD_FAILED };
}

/** 미리보기 · 상세를 다시 읽는 거절 — 서버 판정이 화면과 다르다 */
const RELOAD_CODES = new Set([
  /** 버전 불일치 · 동시 변경 · 같은 화면으로 다시 보냄 */
  'ORDER_037',
  /** 정리 대상 아님(읽는 사이 처리됨 등) */
  'ORDER_041',
  /** 정리 방법 · 주문 상태가 미리보기와 다름 */
  'ORDER_076',
  /** 본문 형식(버전 · 주문 상태 · 정리 방법) — 미리보기가 낡았거나 화면 결함이다 */
  'ORDER_169',
  'ORDER_176',
  'ORDER_177',
  /** 없는 클레임 · 아이디 형식 — 상세를 다시 읽으면 없는 클레임 안내가 된다 */
  'ORDER_032',
  'ORDER_166',
]);

/** 서버 문구를 보이고 미리보기만 다시 읽는 거절 — 같은 판정으로 다시 눌러도 막힌다. 실행 버튼은 새 미리보기의 막힌 이유를 따른다 */
const BLOCKED_CODES = new Set([
  /** 정리 방법을 정할 수 없음 · 다른 취소 진행 중 · 배송 완료 주문의 다른 반품 진행 중 */
  'ORDER_074',
  /** 환불 합계 불일치 */
  'ORDER_075',
  /** 재시도 스케줄러 꺼짐(503) */
  'ORDER_040',
  /** 주문 정리 꺼짐 · 운영 DDL 미적용(503) */
  'ORDER_077',
]);

export type OrderSettlementFailure =
  /** 403 — 공통 403 안내. 확인 단계는 닫는다 */
  | { kind: 'access'; denied: 'forbidden' }
  /** 사유 칸 오류 — 확인 단계와 입력을 그대로 두고 칸 아래에 보인다 */
  | { kind: 'reason'; message: string }
  /** 쓰기 401 — 확인 단계와 입력을 그대로 두고 확인 단계 전체 오류로 보인다 */
  | { kind: 'form'; message: string }
  /** 서버 문구를 보이고 미리보기만 다시 읽어 실제 막힌 이유를 보인다(상세는 바뀌지 않았다) */
  | { kind: 'blocked'; message: string }
  /** 문구를 보이고 상세를 다시 읽은 뒤(아직 정리 대상이면) 미리보기도 다시 읽는다 */
  | { kind: 'reload'; message: string };

/** 실행 실패 → 화면 처리. 결과 모름(502 · 504 · 연결 끊김)과 알 수 없는 실패는 상세를 다시 읽어 실제 상태를 보인다 */
export function orderSettlementFailure(cause: unknown): OrderSettlementFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { kind: 'form', message: DECISION_SESSION_EXPIRED };
  if (denied === 'forbidden') return { kind: 'access', denied };
  if (!(cause instanceof ApiError)) return { kind: 'reload', message: ORDER_SETTLEMENT_UNKNOWN };
  if (cause.kind === 'unknownOutcome' || cause.kind === 'network')
    return { kind: 'reload', message: ORDER_SETTLEMENT_UNKNOWN };
  const code = cause.code;
  if (code && REASON_CODES.has(code)) return { kind: 'reason', message: cause.message };
  if (code && BLOCKED_CODES.has(code)) return { kind: 'blocked', message: cause.message };
  if (code && RELOAD_CODES.has(code)) return { kind: 'reload', message: cause.message };
  if (code && cause.status !== null && cause.status >= 400 && cause.status < 500)
    return { kind: 'reload', message: cause.message };
  return { kind: 'reload', message: ORDER_SETTLEMENT_UNKNOWN };
}
