package com.commercefoundry.domainlayer.salesreport.application.exception;

/**
 * 어드민 매출 리포트 API 요청 검증 메시지 — {@code "<코드>:<문구>"} ({@code coding-conventions.md} §8). 대역은 {@code SALES_REPORT_1xx} 다.
 */
public final class SalesReportValidationMessage {

    public static final String PAGE_MIN = "SALES_REPORT_101:page 는 0 이상이어야 합니다.";
    public static final String SIZE_RANGE = "SALES_REPORT_102:size 는 1 이상 100 이하여야 합니다.";
    public static final String REQUEST_KEY_PATTERN = "SALES_REPORT_103:Idempotency-Key 는 영문 · 숫자로 시작하는 영문 · 숫자 · 하이픈 · 밑줄 16 ~ 80자여야 합니다.";
    public static final String REPORT_ID_POSITIVE = "SALES_REPORT_104:reportId 는 양수여야 합니다.";

    private SalesReportValidationMessage() {
    }
}
