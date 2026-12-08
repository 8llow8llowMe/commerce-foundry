package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Schema(description = "운영 비서 순매출 질문 조회")
public record AssistantSalesQuestionResponse(
    @Schema(description = "질문 작업 아이디", example = "9250000000000001") String questionId,
    @Schema(description = "질문 작업 상태") CodeNameDescriptionMetadata status,
    @Schema(description = "질문 재시도 예정 시각", nullable = true) Instant retryScheduledAt,
    @Schema(description = "저장 입력을 확인한 성공 질문의 원천 관측", nullable = true) Source source
) {

    @Schema(description = "순매출 리포트 작업 관측")
    public record Source(
        @Schema(description = "원천 리포트 작업 아이디", example = "9250000000000002") String jobId,
        @Schema(description = "기간 단위") CodeNameDescriptionMetadata periodType,
        @Schema(description = "시작일 (포함)", example = "2026-11-30") LocalDate startDate,
        @Schema(description = "종료일 (포함)", example = "2026-11-30") LocalDate endDate,
        @Schema(description = "질문이 지정한 매장 시간대", example = "Asia/Seoul") String zone,
        @Schema(description = "질문이 지정한 통화", example = "KRW") String currency,
        @Schema(description = "원천 작업 상태") CodeNameDescriptionMetadata status,
        @Schema(description = "원천 재시도 예정 시각", nullable = true) Instant retryScheduledAt,
        @Schema(description = "원천이 성공했을 때의 저장 근거", nullable = true) Evidence evidence
    ) {
    }

    @Schema(description = "저장된 순매출 근거")
    public record Evidence(
        @Schema(description = "근거 상태 (AVAILABLE · PARTIAL · UNVERIFIED)") CodeNameDescriptionMetadata status,
        @Schema(description = "확인된 리포트 아이디", example = "9250000000000003", nullable = true) String reportId,
        @Schema(description = "확인된 리포트 생성 시각", nullable = true) Instant generatedAt,
        @Schema(description = "확인된 날짜의 순매출") List<Day> dailyNetSales,
        @Schema(description = "근거를 모두 확인한 기간의 순매출", nullable = true) MoneyItem periodNetSales
    ) {
    }

    @Schema(description = "날짜별 순매출")
    public record Day(
        @Schema(description = "매장 시간대 날짜", example = "2026-11-30") LocalDate date,
        @Schema(description = "일별 순매출") MoneyItem netSales
    ) {
    }
}
