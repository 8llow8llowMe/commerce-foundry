package com.commercefoundry.domainlayer.settlement.application.exception;

/** 정산 요청 DTO 의 필드별 검증 코드 ({@code coding-conventions.md} §8-2). 날짜 범위(오늘 기준)는 시계가 필요해 Processor 가 {@code SETTLEMENT_102} 로 본다. */
public final class SettlementValidationMessage {

    public static final String SOLD_DATE_REQUIRED = "SETTLEMENT_101:매출일은 필수입니다.";

    // 어드민 정산 조회 (GET /api/v1/admin/settlements · /mismatches, #219 PR3a) — 102 는 SettlementErrorCode 가 쓴다. 필수 · 형식 오류는 핸들러가 이 코드로 답한다
    public static final String QUERY_FROM_REQUIRED = "SETTLEMENT_103:조회 시작일은 필수입니다.";
    public static final String QUERY_FROM_FORMAT = "SETTLEMENT_104:조회 시작일 형식이 올바르지 않습니다. 2026-11-20 처럼 입력해 주세요.";
    public static final String QUERY_TO_REQUIRED = "SETTLEMENT_105:조회 종료일은 필수입니다.";
    public static final String QUERY_TO_FORMAT = "SETTLEMENT_106:조회 종료일 형식이 올바르지 않습니다. 2026-11-20 처럼 입력해 주세요.";
    public static final String PAGE_MIN = "SETTLEMENT_107:페이지는 0 이상이어야 합니다.";
    public static final String SIZE_RANGE = "SETTLEMENT_108:페이지 크기는 1~100이어야 합니다.";
    public static final String MISMATCH_STATUS_INVALID = "SETTLEMENT_109:처리 상태 값이 올바르지 않습니다.";
    public static final String MISMATCH_TYPE_INVALID = "SETTLEMENT_110:불일치 종류 값이 올바르지 않습니다.";

    // 어드민 불일치 직접 해소 (POST /api/v1/admin/settlements/mismatches/{mismatchId}/resolve, #219 PR3b) — 111~113 은 SettlementErrorCode 가 쓴다
    public static final String RESOLVE_MISMATCH_ID_POSITIVE = "SETTLEMENT_114:불일치 아이디가 올바르지 않습니다.";
    public static final String RESOLVE_REASON_REQUIRED = "SETTLEMENT_115:해소 사유를 적어 주세요.";
    public static final String RESOLVE_REASON_LENGTH_MAX = "SETTLEMENT_116:해소 사유는 500자 이하로 적어 주세요.";
    public static final String RESOLVE_REASON_INVALID_CHARACTER = "SETTLEMENT_117:해소 사유에는 줄바꿈 · 탭 같은 제어 문자나 깨진 문자를 쓸 수 없습니다.";

    // 결제별 수수료 조회 (GET /internal/v1/settlements/payment-fees?ids=, #362) — 벌크 규칙(api-design-guide.md §1-3). 숫자가 아니면 PAYMENT_198, 파라미터가 없으면 PAYMENT_199
    public static final String PAYMENT_FEE_IDS_REQUIRED = "SETTLEMENT_118:ids 는 필수입니다.";
    public static final String PAYMENT_FEE_IDS_SIZE_MAX = "SETTLEMENT_119:ids 는 최대 100개입니다.";
    public static final String PAYMENT_FEE_ID_POSITIVE = "SETTLEMENT_120:id 는 양수여야 합니다.";

    private SettlementValidationMessage() {
    }
}
