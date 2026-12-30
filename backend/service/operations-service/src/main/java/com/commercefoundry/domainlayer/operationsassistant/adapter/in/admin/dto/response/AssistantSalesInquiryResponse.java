package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Schema(description = "운영 비서 매출 문장 문의 조회. 질문 문장은 돌려주지 않는다")
public record AssistantSalesInquiryResponse(
    @Schema(description = "문의 아이디", example = "9250000000000001")
    String inquiryId,

    @Schema(description = "상태 (QUEUED · RUNNING · RETRY_WAITING · SUCCEEDED · FAILED · CANCELLED · LEASE_EXPIRED)")
    CodeNameDescriptionMetadata status,

    @Schema(description = "다시 시도할 시각. RETRY_WAITING 일 때만 있다", nullable = true)
    Instant retryScheduledAt,

    @Schema(description = "실패 안내 문구. FAILED 일 때만 있다", example = "질문을 해석하지 못했습니다. 표현을 바꿔 다시 질문해 주세요.", nullable = true)
    String failureNotice,

    @Schema(description = "답. SUCCEEDED 이고 저장된 답을 확인했을 때만 있다", nullable = true)
    Answer answer
) {

    @Schema(name = "AssistantSalesInquiryAnswer", description = "매출 문장 문의의 답")
    public record Answer(
        @Schema(description = "답한 집계 (NET_SALES · TOP_PRODUCTS · CATEGORY_SALES · UNSUPPORTED)")
        CodeNameDescriptionMetadata kind,

        @Schema(description = "답하지 못한 이유. UNSUPPORTED 일 때만 있다 (CHANNEL · OTHER_BREAKDOWN · SPECIFIC_TARGET · COMPARISON · NOT_SALES · UNCLEAR · "
            + "PERIOD_REQUIRED · PERIOD_INVALID · PERIOD_NOT_STARTED · PERIOD_TOO_LONG)", nullable = true)
        CodeNameDescriptionMetadata unsupportedReason,

        @Schema(description = "해석한 기간. UNSUPPORTED 면 PERIOD_TOO_LONG 일 때만 있다", nullable = true)
        Period period,

        @Schema(description = "질문이 정한 통화. 정하지 않았거나 UNSUPPORTED 면 null 이고, 그때는 기록이 있는 통화를 모두 답한다", example = "USD", nullable = true)
        String requestedCurrency,

        @Schema(description = "근거 상태 (AVAILABLE · PARTIAL · EMPTY · TRUNCATED · NOT_APPLICABLE)")
        CodeNameDescriptionMetadata evidence,

        @Schema(description = "기간의 일수. UNSUPPORTED 면 null", example = "7", nullable = true)
        Integer periodDays,

        @Schema(description = "기간에서 매출 기록이 있는 일수 (통화와 무관). UNSUPPORTED 면 null", example = "6", nullable = true)
        Integer recordedDays,

        @Schema(description = "매출 기록이 없는 날짜 (통화와 무관, 최대 31개)", example = "[\"2026-12-02\"]")
        List<LocalDate> missingDates,

        @Schema(description = "상품이 많아 일부가 집계에서 빠진 날짜. TRUNCATED 일 때만 있다", example = "[]")
        List<LocalDate> truncatedDates,

        @Schema(description = "통화별 값. 통화를 섞거나 환산하지 않는다. UNSUPPORTED · EMPTY 면 빈 배열")
        List<Currency> currencies,

        @Schema(description = "화면에 그대로 보여 줄 답 문장", example = "2026-12-01 ~ 2026-12-07의 순매출은 1,290,000원(주문 12건)입니다. 취소와 환불을 뺀 금액입니다.")
        String text,

        @Schema(description = "함께 보여 줄 안내 문구")
        List<String> notices,

        @Schema(description = "답한 시각")
        Instant answeredAt
    ) {
    }

    @Schema(name = "AssistantSalesInquiryPeriod", description = "답한 기간 (둘 다 포함)")
    public record Period(
        @Schema(description = "기간 코드 (YESTERDAY · THIS_WEEK · LAST_WEEK · THIS_MONTH · LAST_MONTH · LAST_7_DAYS · LAST_30_DAYS · DATE_RANGE)", example = "LAST_7_DAYS")
        String code,

        @Schema(description = "기간 이름", example = "최근 7일")
        String name,

        @Schema(description = "시작일", example = "2026-12-01")
        LocalDate startDate,

        @Schema(description = "종료일", example = "2026-12-07")
        LocalDate endDate,

        @Schema(description = "매장 시간대", example = "Asia/Seoul")
        String zone,

        @Schema(description = "아직 끝나지 않은 날을 빼려고 종료일을 앞당겼으면 true", example = "false")
        boolean clamped
    ) {
    }

    @Schema(name = "AssistantSalesInquiryCurrencyAnswer", description = "통화별 값")
    public record Currency(
        @Schema(description = "통화", example = "KRW")
        String currency,

        @Schema(description = "취소 · 환불을 뺀 순매출. NET_SALES 일 때만 있다", nullable = true)
        MoneyItem netSales,

        @Schema(description = "주문 수. NET_SALES 일 때만 있다", example = "12", nullable = true)
        Long orderCount,

        @Schema(description = "순위 (상품 최대 5개, 카테고리 최대 10개). NET_SALES · TRUNCATED 면 빈 배열")
        List<Row> rows
    ) {
    }

    @Schema(name = "AssistantSalesInquiryRow", description = "순위 한 줄")
    public record Row(
        @Schema(description = "주문 금액 순위", example = "1")
        int rank,

        @Schema(description = "상품 이름 또는 카테고리 이름", example = "린넨 저고리")
        String name,

        @Schema(description = "주문 수량", example = "5")
        long quantity,

        @Schema(description = "환불을 빼지 않은 주문 금액")
        MoneyItem amount
    ) {
    }
}
