import type { Money } from '@cf/api-client';
import type { CodeName } from '@/lib/product/detail';

/**
 * 어드민 클레임 API(#17 · BE PR #574 · #680 · #686 · #696, order-service `ClaimAdminController`) — 목록 · 상세 조회,
 * 결제 후 취소 "다시 시도"(`POST {claimId}/retries`), 수동 환불 확정(`POST {claimId}/refund-confirmation`) ·
 * 재고 복원 없이 종결(`POST {claimId}/completion`), 반품 승인 · 거절(`POST {claimId}/return-approval` · `return-rejection`, #17 B2c-2).
 * 결제 후 취소 거절(`POST {claimId}/cancellation-rejection`, #17 A4 · #816)은 대표의 결정이다. BFF 는 범용 프록시(`app/api/[...path]`)가 그대로 넘긴다.
 */
export const ADMIN_CLAIMS_PATH = '/api/v1/admin/claims';
export const adminClaimPath = (claimId: string) =>
  `${ADMIN_CLAIMS_PATH}/${encodeURIComponent(claimId)}`;
export const adminClaimRetryPath = (claimId: string) => `${adminClaimPath(claimId)}/retries`;
/** 수동 환불 확정(#17 A3, SETTLEMENT_MANAGE) — 결제사를 부르지 않고 기록만 한다 */
export const adminClaimRefundConfirmationPath = (claimId: string) =>
  `${adminClaimPath(claimId)}/refund-confirmation`;
/** 재고 복원 없이 종결(#17 A3, SETTLEMENT_MANAGE) — 재고 서비스를 부르지 않고 닫기만 한다 */
export const adminClaimCompletionPath = (claimId: string) =>
  `${adminClaimPath(claimId)}/completion`;
/** 결제 후 취소 거절(#17 A4 · #816, SETTLEMENT_MANAGE) — 결제사에 환불이 없음을 서버가 확인한 뒤 취소 요청 전 상태로 되돌린다. 환불 · 재고 복원은 하지 않는다 */
export const adminClaimCancellationRejectionPath = (claimId: string) =>
  `${adminClaimPath(claimId)}/cancellation-rejection`;
/**
 * '환불 없음' 수동 확정(#795, SETTLEMENT_MANAGE) — 결제사 조회로 무환불을 확인할 수 없는 결제(취소 거절 409 `ORDER_078`)의 취소를
 * 대표가 결제사 관리자 화면에서 확인한 근거로 거절한다. 결제 쪽 '환불 없음' 봉인은 되돌릴 수 없다
 */
export const adminClaimNoRefundConfirmationPath = (claimId: string) =>
  `${adminClaimPath(claimId)}/no-refund-confirmation`;
/** 반품 승인(#17 B2c-2, ORDER_MANAGE) — 같은 요청에서 결제사 환불 · 재고 복원까지 이어 간다 */
export const adminClaimReturnApprovalPath = (claimId: string) =>
  `${adminClaimPath(claimId)}/return-approval`;
/** 반품 거절(#17 B2c-2, ORDER_MANAGE) — 환불 없이 닫는다 */
export const adminClaimReturnRejectionPath = (claimId: string) =>
  `${adminClaimPath(claimId)}/return-rejection`;
/**
 * 주문 정리(#695 PR-3 · 반품 PR-4) — 미리보기 GET(SETTLEMENT_READ) · 실행 POST(SETTLEMENT_MANAGE), 둘 다 대표만.
 * 환불은 기록됐는데 주문 상태가 맞지 않아 멈춘 결제 후 취소 · 승인된 반품(`ORDER_STATUS_MISMATCH`)을 정리한다. 결제사에 환불을 요청하지 않는다
 */
export const adminClaimOrderSettlementPath = (claimId: string) =>
  `${adminClaimPath(claimId)}/order-settlement`;

/** 서버 `ClaimAdminFilter.Type` — 목록 조건에만 쓴다(다른 값은 400). 취소는 결제 뒤 출고 전 주문의 취소 클레임이다 */
export const CLAIM_TYPES = ['RETURN', 'CANCELLATION'] as const;
export type ClaimTypeCode = (typeof CLAIM_TYPES)[number];

/**
 * 서버 `ClaimAdminFilter.Status` — 목록 조건에만 쓴다(다른 값은 400). 서버 순서와 같다. 실패 둘은 운영자 확인이 필요한 상태다.
 * 승인 · 거절은 반품 승인 · 거절 API(#17 B2c-2) 뒤에 행이 생긴다.
 */
export const CLAIM_STATUSES = [
  'REQUESTED',
  'APPROVED',
  'REFUNDED',
  'COMPLETED',
  'REJECTED',
  'REFUND_FAILED',
  'RESTORATION_FAILED',
] as const;
export type ClaimStatusCode = (typeof CLAIM_STATUSES)[number];

/** 조건 고르기용 이름 — 서버 `Claim.Type` · `Claim.Status` displayName 과 같다. 응답에 온 값은 응답의 `name` 을 그대로 보인다 */
export const CLAIM_TYPE_LABELS: Record<ClaimTypeCode, string> = {
  RETURN: '반품',
  CANCELLATION: '취소',
};
export const CLAIM_STATUS_LABELS: Record<ClaimStatusCode, string> = {
  REQUESTED: '접수',
  APPROVED: '승인',
  REFUNDED: '환불 완료',
  COMPLETED: '완료',
  REJECTED: '거절',
  REFUND_FAILED: '환불 실패',
  RESTORATION_FAILED: '재고 복원 실패',
};

/** `ClaimAdminItem`. 시각은 UTC ISO 다 */
export type ClaimListItem = {
  claimId: string;
  orderId: string;
  type: CodeName;
  status: CodeName;
  /** 예상 환불액 — null 은 미산정이며 0원과 다르다. 화면은 계산하지 않고 그대로 보인다 */
  expectedRefund: Money | null;
  requestedAt: string;
};

/**
 * `ClaimAdminLineItem`. 상품 이름 · 옵션은 내려오지 않는다 — 주문 상세 응답에도 주문 항목 아이디가 없어
 * 화면에서 이어 붙이지 않는다(순서로 짐작하지 않는다). 상품은 주문 상세에서 확인한다.
 */
export type ClaimLine = {
  orderItemId: string;
  quantity: number;
  reason: CodeName;
};

/**
 * `ClaimAdminRecoveryItem` — 결제 후 취소 처리 상황(#17 A2b). 다시 시도할 수 있는지의 정본은 서버의 `retryable` 이다 —
 * 결제사 거절 환불(`REFUND_REJECTED`) · 결제 취소 키 기한(접수 + 14일)이 lease 안에 끝나는 건은 서버가 false 로 준다.
 */
export type ClaimRecovery = {
  /** NO_ACTION · AUTO_PROCESSING · REFUND_UNCONFIRMED · REFUND_REJECTED · RESTORATION_UNCONFIRMED · RESTORATION_REJECTED · ORDER_STATUS_MISMATCH. name · description 을 그대로 보인다 */
  situation: CodeName;
  /** 자동 처리가 다시 확인할 시각(UTC ISO). 자동 처리 중이 아니면 null */
  nextAutomaticAttemptAt: string | null;
  retryable: boolean;
  /**
   * 지금 "환불 완료로 확정" 을 할 수 있는가(#17 A3). 보는 사람의 권한과 무관한 클레임 판정이다 — 화면은 역할로 한 번 더 거른다.
   * 주문 상태는 실행 때 다시 보므로 true 여도 409 `ORDER_041` 일 수 있다.
   */
  refundConfirmable: boolean;
  /** 지금 "재고 복원 없이 종결" 을 할 수 있는가(#17 A3). `refundConfirmable` 과 같은 규칙이다 */
  completable: boolean;
  /**
   * 지금 "취소 거절" 을 할 수 있는가(#17 A4). 결제사가 환불을 거절해 실패한 취소 접수를 대표가 거절로 닫는다 — 클레임만 본 후보라
   * 서버가 요청 시 무환불 여부와 거절 조건을 판정한다. 결제사 거절 환불 실패에서는 `refundConfirmable` 과 함께 true 다(둘 중 하나를 고른다).
   * 보는 사람의 권한과 무관하다.
   */
  cancellationRejectable: boolean;
  /** 마지막 운영자 결정(확정 · 종결 · 취소 거절). 없으면 null. 마지막 결정만 남는다(확정 뒤 종결하면 확정 사유는 덮인다, BE #694) */
  lastDecision: ClaimDecision | null;
  /** 화면 버전 — 다시 시도 · 확정 · 종결 본문의 `expectedVersion` 으로 그대로 보낸다(멱등 키 대신 낙관적 버전으로 겹친 요청을 막는다) */
  version: number;
};

/** `ClaimAdminRecoveryItem.DecisionItem` — 결정자 아이디는 내려오지 않는다(감사 로그 · 주문 이력에 남는다) */
export type ClaimDecision = {
  /** 판단 근거 — plain text 라 React 텍스트로만 보인다 */
  reason: string;
  /** 결정 시각(UTC ISO) */
  decidedAt: string;
};

/** 반품 귀책 — 서버 `ReturnRefundPolicy.Fault`. 승인 본문의 `fault` 로 보낸다 */
export const RETURN_FAULTS = ['CUSTOMER', 'SELLER'] as const;
export type ReturnFaultCode = (typeof RETURN_FAULTS)[number];

/** `ClaimAdminReturnDecisionItem.RefundItem` — 귀책 하나의 정책 환불액(차감 전). **0 이하일 수 있다**(그 귀책으로는 승인할 수 없다) */
export type ReturnRefundOption = { fault: CodeName; amount: Money };

/**
 * `ClaimAdminReturnDecisionItem` — 반품 결정 미리보기(#17 B2c). 접수(REQUESTED) 반품에만 있고 그 밖은 null 이다.
 * 잠그지 않은 표시용이라 승인 API 가 같은 판정 · 산식을 다시 한다.
 */
export type ReturnDecision = {
  /** 지금 승인할 수 있는가 — `reason` 이 null 일 때만 true */
  approvable: boolean;
  /** 지금 거절할 수 있는가 — `reason` 이 NOT_DECIDABLE 일 때만 false */
  rejectable: boolean;
  /** 승인할 수 없는 이유 — NOT_DECIDABLE · RETURN_IN_FLIGHT · NOT_CALCULABLE · REFUND_NOT_OPEN. name · description 을 그대로 보인다 */
  reason: CodeName | null;
  /** 항목 사유로 정한 기본 귀책(CUSTOMER · SELLER) — 운영자가 검수 뒤 바꿀 수 있다 */
  defaultFault: CodeName;
  /** 승인할 수 있거나 REFUND_NOT_OPEN(표시용)일 때만 CUSTOMER · SELLER 순으로 있고, 아니면 빈 배열이다 */
  refundByFault: ReturnRefundOption[];
};

/** `ClaimAdminReturnApprovalItem` — 승인된 반품의 승인 기록. 승인자 아이디는 내려오지 않는다. 환불액은 상세의 `expectedRefund` 다 */
export type ReturnApproval = {
  fault: CodeName;
  restock: boolean;
  deduction: Money;
  /** 승인 시각(UTC ISO) */
  approvedAt: string;
};

export type ManualRefundChannel = 'PG' | 'OFF_PG';

/**
 * 주문 정리 방법 — 취소는 CANCEL_ORDER · RESUME_ORDER · KEEP_ORDER · CLOSE_WITHOUT_RESTOCK, 반품(PR-4)은 COMPLETE_RETURN · RESUME_DELIVERED · KEEP_ORDER.
 * 화면은 `name` · `description` 을 그대로 보이고 code 는 실행 본문 `expectedAction` 으로 그대로 돌려보낸다 — 모르는 코드도 깨지지 않게 string 을 허용한다
 */
export type ClaimOrderSettlementActionCode =
  | 'CANCEL_ORDER'
  | 'RESUME_ORDER'
  | 'KEEP_ORDER'
  | 'CLOSE_WITHOUT_RESTOCK'
  | 'COMPLETE_RETURN'
  | 'RESUME_DELIVERED'
  | (string & {});

/**
 * 주문 정리 안내(표시 전용 — 실행 본문에 보내지 않는다). 취소 RETRIEVE_SHIPPED_GOODS · REMAINING_QUANTITY_SHIPS,
 * 반품 MANUAL_RESTOCK_CHECK · RETURN_NOT_RESTOCKED · OTHER_RETURN_OPEN · PURCHASE_CONFIRMED_KEPT,
 * 유형과 무관한 OTHER_UNSETTLED_CANCELLATION · OTHER_UNSETTLED_RETURN(같은 주문에 정리할 클레임이 더 있음). 모르는 코드도 그대로 보인다
 */
export type ClaimOrderSettlementNoticeCode =
  | 'RETRIEVE_SHIPPED_GOODS'
  | 'REMAINING_QUANTITY_SHIPS'
  | 'MANUAL_RESTOCK_CHECK'
  | 'RETURN_NOT_RESTOCKED'
  | 'OTHER_RETURN_OPEN'
  | 'PURCHASE_CONFIRMED_KEPT'
  | 'OTHER_UNSETTLED_CANCELLATION'
  | 'OTHER_UNSETTLED_RETURN'
  | (string & {});

/**
 * `ClaimOrderSettlementPreviewResponse`(#695 PR-3 · 반품 PR-4) — 잠그지 않은 표시용 판정이다. 실행이 잠근 뒤 같은 판정을 다시 한다.
 * 막힌 이유는 `blocker` 로만 본다(`refundCheck.matched` 로 판단하지 않는다). 취소 · 반품 클레임이 같은 모양이다.
 */
export type ClaimOrderSettlementPreview = {
  claimId: string;
  orderId: string;
  /** 실행 본문의 `expectedVersion` 으로 그대로 보낸다 — 상세의 `recovery.version` 과 같은 값이다 */
  version: number;
  /** 정리 방법(`ClaimOrderSettlementActionCode`) — 실행 본문의 `expectedAction` 으로 code 를 그대로 보낸다. 정하지 못했으면 null */
  action: (CodeName & { code: ClaimOrderSettlementActionCode }) | null;
  /** FEATURE_OFF · NOT_TARGET · ORDER_NOT_SETTLEABLE · OTHER_CANCELLATION_OPEN · REFUND_TOTAL_MISMATCH · AUTO_PROCESSING_OFF. 정리할 수 있으면 null */
  blocker: CodeName | null;
  /** `blocker` 가 null 일 때만 true */
  settleable: boolean;
  /** 지금 주문 상태 — 실행 본문의 `expectedOrderStatus` 로 code 를 그대로 보낸다. 주문이 없으면 null */
  orderStatus: CodeName | null;
  /** 정리 뒤 주문 상태. 정리 방법이 없으면 null */
  nextOrderStatus: CodeName | null;
  /**
   * 이 클레임의 수량을 재고로 되돌리는가 — 서버 판정 값이 정본이다(취소: CLOSE_WITHOUT_RESTOCK 이 아닌 방법, 반품: 승인 때 고른 `restock`).
   * 정리 방법으로 짐작하지 않는다
   */
  restoresStock: boolean;
  /** 돈 대조 — 저장된 값만 본다. 금액이 null 이면 계산할 수 없음(0원과 다르다) */
  refundCheck: {
    paid: Money | null;
    /** 기록된 환불 합 — 정산된 취소 환불 + 정산된 반품 환불 */
    settledRefund: Money | null;
    /**
     * 이 주문에서 환불이 기록된 반품 전부의 차감액 합(승인 기록의 차감). 정산된 반품이 없으면 null.
     * BE #1754 머지 전 응답 호환용 선택 필드 — 머지 뒤 `Money | null` 로 좁힐 수 있다
     */
    returnDeduction?: Money | null;
    /**
     * 있어야 할 환불 합. 일부만 반품된 주문이면 null 이고 그때 서버는 상한(`settledRefund` + `returnDeduction` ≤ `paid`)만 대조한다 —
     * `matched` 가 true 일 수 있다
     */
    expectedSettledRefund: Money | null;
    matched: boolean;
  };
  /** 안내(`ClaimOrderSettlementNoticeCode`). 없으면 빈 배열 */
  notices: (CodeName & { code: ClaimOrderSettlementNoticeCode })[];
};

/** `ClaimAdminResponse` — 항목은 주문 항목 아이디 오름차순. 운영자 동작도 현재 상세를 반환한다. */
export type ClaimDetail = ClaimListItem & {
  /** 수동 환불 확정 POST 응답의 결제 기록. 상세 조회와 다른 동작은 null이다. */
  refundConfirmation?: {
    outcome: CodeName;
    channel: CodeName | null;
    /** 결제사 잔액으로 대조했으면 true, 대조 없이 근거로 기록했으면 false, 모르면 null(#879). 기존 응답은 필드를 생략할 수 있다 */
    pgReconciled?: boolean | null;
  } | null;
  items: ClaimLine[];
  recovery: ClaimRecovery;
  /**
   * 기존 서버 결정 이력. 과거 결정에는 마지막 결정만 남아 있을 수 있다.
   * `kind` 는 REFUND_CONFIRMATION · COMPLETION · CANCELLATION_REJECTION · ORDER_SETTLEMENT(주문 정리, #695) 등이다.
   */
  decisionHistory?: (ClaimDecision & { kind: string })[];
  /** 승인된 반품에만 있다(승인 전 · 거절 반품과 취소는 null) */
  returnApproval: ReturnApproval | null;
  /** 접수(REQUESTED) 반품에만 있다 */
  returnDecision: ReturnDecision | null;
};
