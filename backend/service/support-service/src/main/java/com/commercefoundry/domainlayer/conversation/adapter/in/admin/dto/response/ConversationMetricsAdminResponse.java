package com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Schema(description = "상담 일별 지표 조회 응답")
public record ConversationMetricsAdminResponse(

    @Schema(description = "서울 달력의 시작 날짜(포함)", example = "2026-11-01")
    LocalDate from,

    @Schema(description = "서울 달력의 끝 날짜(제외)", example = "2026-12-01")
    LocalDate to,

    @Schema(description = "집계 기준 시간대", example = "Asia/Seoul")
    String zone,

    @Schema(description = "조회 기간의 날짜 오름차순")
    List<Day> days
) {
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Schema(description = "한 날짜의 상담 지표. 집계가 없는 날은 상담 시각·건수·비율이 null")
    public record Day(

        @Schema(description = "서울 달력의 집계 기준일")
        LocalDate metricDate,

        @Schema(description = "UTC 관측 제외 경계. 집계가 저장되지 않았으면 null", nullable = true)
        Instant asOf,

        @Schema(description = "접수 건수이자 이관률 분모", nullable = true)
        Long receivedCount,

        @Schema(description = "이관 요청 건수이자 이관률 분자", nullable = true)
        Long handoffRequestedCount,

        @Schema(description = "0~1 비율. 분모가 0이거나 미집계면 null", nullable = true)
        BigDecimal handoffRate,

        @Schema(description = "최초 종료 건수. 해결 종료와 일반 종료의 합계", nullable = true)
        Long terminalCount,

        @Schema(description = "최초 종료 상태가 RESOLVED인 건수", nullable = true)
        Long resolvedCount,

        @Schema(description = "최초 종료 상태가 CLOSED인 건수", nullable = true)
        Long closedCount,

        @Schema(description = "AI 미확인 종료 후보 건수", nullable = true)
        Long unconfirmedAiClosureCandidateCount,

        @Schema(description = "미확인 종료 전체 건수. 현재 미산출", nullable = true)
        Long unconfirmedClosureCount,

        @Schema(description = "이탈 건수. 현재 미산출", nullable = true)
        Long abandonedCount,

        @Schema(description = "AI 자동 해결률. 현재 미산출", nullable = true)
        BigDecimal automaticResolutionRate,

        @Schema(description = "재문의율. 현재 미산출", nullable = true)
        BigDecimal recontactRate,

        @Schema(description = "같은 컷오프에서 관측한 원장 비용과 토큰")
        AiUsage aiUsage
    ) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiUsage(
        Status status,
        List<CostGroup> groups,
        @Schema(description = "저장된 비용 관측을 확인한 UTC 시각. 미집계, 조회 실패 또는 원장 실시간 조회면 null", nullable = true)
        Instant capturedAt
    ) {
        public enum Status { NOT_AGGREGATED, UNAVAILABLE, UNOBSERVED, OBSERVED }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CostGroup(
        String feature, String provider, String model, String costCurrency, Tokens measuredTokens,
        @Schema(description = "원장 정산액 합. micro-USD 정수", nullable = true) Long settledCostMicros,
        @Schema(description = "실측 정산액. micro-USD 정수", nullable = true) Long measuredCostMicros,
        @Schema(description = "추정 정산액. micro-USD 정수", nullable = true) Long estimatedSettledCostMicros,
        @Schema(description = "미정산 예약액. micro-USD 정수", nullable = true) Long pendingEstimateMicros
    ) {
    }

    public record Tokens(long inputTokens, long outputTokens, long cacheCreationInputTokens, long cacheReadInputTokens) {
    }
}
