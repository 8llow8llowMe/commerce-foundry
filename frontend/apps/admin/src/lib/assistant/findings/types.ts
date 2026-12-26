import type { CodeName } from '@/lib/product/detail';

/**
 * 어드민 운영 비서 탐지 결과 목록(#224, operations-service `AssistantFindingAdminController`) —
 * `GET /api/v1/admin/assistant/findings?status=&type=&page=&size=`(no-store). BFF 는 범용 프록시(`app/api/[...path]`)가 그대로 넘긴다.
 * 계약 정본은 `backend/docs/api-design-guide.md` 탐지 결과 행과 `backend/docs/operations-assistant.md` 탐지 절이다.
 */
export const ADMIN_FINDINGS_PATH = '/api/v1/admin/assistant/findings';

/** 화면 주소 — 권한은 `ROUTE_PERMISSIONS` 의 any-of(FULFILLMENT_READ · ORDER_READ · SETTLEMENT_READ) */
export const FINDINGS_ROUTE = '/assistant/findings';

/** 서버 `AssistantFindingStatusFilter` — 기본 OPEN. 다른 값은 400 이라 화면은 이 셋만 보낸다 */
export const FINDING_STATUSES = ['OPEN', 'RESOLVED', 'EXPIRED'] as const;
export type FindingStatusCode = (typeof FINDING_STATUSES)[number];

/**
 * 서버 `AssistantFindingType` — 목록 조건(`type`)에 쓴다. 모르는 · 권한 밖 · 꺼진 종류는 서버가 403 이 아니라 빈 페이지로 준다.
 * 응답에 이 밖의 종류가 와도 행은 응답의 `name` 으로 그린다.
 */
export const FINDING_TYPES = [
  'OVERDUE_FULFILLMENT',
  'UNRESOLVED_RETURN',
  'PAYMENT_UNKNOWN_STUCK',
  'REPEATED_CANCELLATION',
  'HIGH_VALUE_ORDER',
  'SHARED_SHIPPING_ADDRESS',
  'PAYMENT_FAILURE_SPIKE',
] as const;
export type FindingTypeCode = (typeof FINDING_TYPES)[number];

/** 조건 고르기용 이름 — 서버 displayName 과 같다. 응답에 온 값은 응답의 `name` 을 그대로 보인다 */
export const FINDING_STATUS_LABELS: Record<FindingStatusCode, string> = {
  OPEN: '확인 필요',
  RESOLVED: '해소',
  EXPIRED: '만료',
};
export const FINDING_TYPE_LABELS: Record<FindingTypeCode, string> = {
  OVERDUE_FULFILLMENT: '출고 지연 주문',
  UNRESOLVED_RETURN: '미처리 반품',
  PAYMENT_UNKNOWN_STUCK: '결제 결과 미확정',
  REPEATED_CANCELLATION: '반복 취소 회원',
  HIGH_VALUE_ORDER: '고액 주문',
  SHARED_SHIPPING_ADDRESS: '같은 배송지 여러 계정',
  PAYMENT_FAILURE_SPIKE: '결제 실패 급증',
};

/**
 * 결제 실패 급증의 `sourceId` — 결제 · 주문 아이디가 아니라 통화의 고정 값이다(서버 `PaymentFailureSpikeFindingProcessor.sourceId`).
 * 통화마다 행이 따로 나와 이름만으로는 구분되지 않으므로 통화 이름으로 바꿔 보인다. 모르는 값은 번호를 보이지 않고 뺀다.
 */
const SPIKE_CURRENCY_NAMES: Readonly<Record<string, string>> = { '1': '원화', '2': '달러' };

/** 종류 이름 — 서버 `name`, 비면 아는 종류의 이름. 둘 다 없으면 코드 값 대신 "기타 탐지"로 보인다 */
export function findingTypeName({
  type,
  sourceId,
}: Pick<FindingItem, 'type' | 'sourceId'>): string {
  const code = FINDING_TYPES.find((item) => item === type?.code);
  const name = type?.name || (code ? FINDING_TYPE_LABELS[code] : '기타 탐지');
  const currency = code === 'PAYMENT_FAILURE_SPIKE' ? SPIKE_CURRENCY_NAMES[sourceId] : undefined;
  return currency ? `${name} · ${currency}` : name;
}

/**
 * `AssistantFindingAdminItem`. 시각은 UTC ISO 다. 주문번호 · 고객 정보 · 금액은 없다 — 원천 화면(`linkPath`)에서 본다.
 * `sourceId` 는 번호 그대로 화면에 보이지 않는다 — 결제 결과 미확정의 원천 아이디는 PG 주문번호와 같은 값이라 로그 · 분석 이벤트에도 싣지 않는다.
 */
export type FindingItem = {
  findingId: string;
  /** `FINDING_TYPES` 중 하나(모르는 값도 name 으로 보인다) */
  type: CodeName;
  /** OPEN · RESOLVED · EXPIRED */
  status: CodeName;
  /** INFO · WARNING · CRITICAL */
  severity: CodeName;
  sourceId: string;
  /** 원천 콘솔 경로(`/admin/...`, 쿼리 허용). null 이면 링크 없음 */
  linkPath: string | null;
  /** 원천 기준 시각 — 종류마다 결제 승인 · 반품 접수 · 승인 요청 시작 · 마지막 취소 접수 · 주문 생성 · 마지막 실패한 승인 요청 */
  occurredAt: string;
  /** 이번 회차를 처음 탐지한 시각 */
  firstDetectedAt: string;
  /** 마지막으로 본 시각 */
  lastSeenAt: string;
  /** 닫힌 시각 — RESOLVED · EXPIRED 일 때만 */
  resolvedAt: string | null;
};
