import type { CodeName } from '@/lib/product/detail';

/**
 * 어드민 수동 환불 대사 목록(#30 · BE #910 B2 PR #952, order-service `ManualRefundReconciliationAdminController`).
 * 수동 환불 확정(#693)으로 payment 에 외부 확인 환불이 기록됐는데 order 클레임 · 주문이 맞춰지지 않은 관측이다.
 * 조회 전용이다 — 서버도 자동 확정하지 않는다. 권한은 `SETTLEMENT_READ`(결제 확인과 같다).
 * BFF 는 범용 프록시(`app/api/[...path]`)가 그대로 넘긴다.
 */
export const ADMIN_REFUND_RECONCILIATIONS_PATH =
  '/api/v1/admin/claims/manual-refund-reconciliations';

/** 화면 주소 — 결제 확인(`/payments`) 아래라 `ROUTE_PERMISSIONS` 의 `SETTLEMENT_READ` 가 그대로 걸린다 */
export const REFUND_RECONCILIATIONS_ROUTE = '/payments/refund-reconciliations';

/** 서버 기본값과 같다(1~100) */
export const PAGE_SIZE = 20;

/**
 * 서버 `ManualRefundObservationReason`. 이름 · 설명은 응답의 `reason.name` · `description` 을 그대로 보인다.
 * 여기서는 "먼저 확인할 건" 을 가르는 데만 코드를 쓴다 — 모르는 코드는 일반 건으로 본다.
 */
export type RefundReconciliationReasonCode =
  | 'PERMANENT_DIVERGENCE'
  | 'CORRELATION_ERROR'
  | 'RESTORATION_FAILED'
  | 'ORDER_CLEANUP_FAILED'
  | 'PENDING';

/**
 * 저절로 맞춰지지 않아 운영자가 먼저 봐야 하는 사유.
 * - `PERMANENT_DIVERGENCE` — 취소는 거절됐는데 결제 원장에 환불이 남았다(주문이 결제 완료로 돌아가 출고될 수 있다)
 * - `CORRELATION_ERROR` — 결제 원장 기록을 주문 클레임에 연결하지 못했다
 */
const URGENT_REASONS: ReadonlySet<string> = new Set<RefundReconciliationReasonCode>([
  'PERMANENT_DIVERGENCE',
  'CORRELATION_ERROR',
]);

export const isPermanentDivergence = (reason: CodeName): boolean =>
  reason.code === 'PERMANENT_DIVERGENCE';

export const isUrgentReason = (reason: CodeName): boolean => URGENT_REASONS.has(reason.code);

/** `ManualRefundReconciliationAdminItem`. 아이디는 문자열이고 시각은 UTC ISO 다 */
export type RefundReconciliationItem = {
  claimId: string;
  paymentId: string;
  /** 연결을 검증하지 못하면 null */
  orderId: string | null;
  reason: CodeName;
  /** order 가 처음 확인한 시각 */
  firstObservedAt: string;
  /** order 가 마지막으로 확인한 시각 */
  lastObservedAt: string;
};

export type RefundReconciliationView = 'all' | 'permanent';

type SearchParams = Record<string, string | string[] | undefined>;

const first = (value: string | string[] | undefined) => (Array.isArray(value) ? value[0] : value);

/** 주소 → 페이지. 숫자 글자 6자리까지만 받고 나머지는 첫 페이지다 — 손으로 고친 주소가 400 이 되지 않게 */
export function parseRefundReconciliationPage(params: SearchParams): number {
  const page = first(params.page);
  return page && /^\d{1,6}$/.test(page) ? Number(page) : 0;
}

export function parseRefundReconciliationView(params: SearchParams): RefundReconciliationView {
  return first(params.view) === 'permanent' ? 'permanent' : 'all';
}

/** 화면 주소. 분류는 화면에서 받은 페이지에만 적용한다. */
export function refundReconciliationsHref(
  page: number,
  view: RefundReconciliationView = 'all',
): string {
  const params = new URLSearchParams();
  if (page > 0) params.set('page', String(page));
  if (view === 'permanent') params.set('view', view);
  const query = params.toString();
  return query ? `${REFUND_RECONCILIATIONS_ROUTE}?${query}` : REFUND_RECONCILIATIONS_ROUTE;
}

/** BFF 경로. 페이지 · 크기는 늘 보낸다 */
export function refundReconciliationsApiPath(page: number): string {
  return `${ADMIN_REFUND_RECONCILIATIONS_PATH}?page=${page}&size=${PAGE_SIZE}`;
}
