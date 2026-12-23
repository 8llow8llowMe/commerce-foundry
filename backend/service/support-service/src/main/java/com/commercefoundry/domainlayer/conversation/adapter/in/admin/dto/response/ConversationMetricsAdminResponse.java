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
    @Schema(description = "한 날짜의 상담 지표. 집계가 없는 날은 상담 시각·건수·이관률이 null. aiResponse · recontact · automaticResolution 은 집계와 무관하게 조회 시점에 읽는다")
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

        @Schema(description = "AI 자동 해결률. automaticResolution.status 가 OBSERVED 일 때만 automaticResolution.rate 와 같은 값이고 그 밖에는 null", nullable = true)
        BigDecimal automaticResolutionRate,

        @Schema(description = "재문의율. recontact.status 가 OBSERVED 일 때만 recontact.rate 와 같은 값이고 그 밖에는 null", nullable = true)
        BigDecimal recontactRate,

        @Schema(description = "같은 컷오프에서 관측한 원장 비용과 토큰")
        AiUsage aiUsage,

        @Schema(description = "AI 응답 실패율. 상담 스냅숏(asOf)과 무관하게 조회 시점의 원장에서 끝난 날만 읽는다")
        AiResponse aiResponse,

        @Schema(description = "재문의 관측. 상담 스냅숏(asOf)과 무관하게 조회 시점에 관측 창이 끝난 날만 읽는다")
        Recontact recontact,

        @Schema(description = "AI 자동 해결 관측. 상담 스냅숏(asOf)과 무관하게 조회 시점에 관측 창이 끝난 날만 읽는다")
        AutomaticResolution automaticResolution
    ) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Schema(description = "대화의 첫 종료 시각(서울 날짜)에 귀속하는 AI 자동 해결 관측. 고객이 해결을 확인한 대화만 해결로 센다. 저장하지 않는다")
    public record AutomaticResolution(

        @Schema(description = "DISABLED: 근거 시작일 설정이 없어 관측하지 않음(나머지 칸 모두 null) · BEFORE_EVIDENCE: 고객 해결 확인을 기록하기 전 날짜 · "
            + "OBSERVING: 관측 창이 끝나지 않음(두 상태는 observationDays 만 값) · NO_ELIGIBLE_TERMINALS: 분모 0으로 rate 미산출 · OBSERVED: rate 산출")
        Status status,

        @Schema(description = "관측 창 N(일, N × 24시간). 재문의 관측과 같은 설정이다. DISABLED 면 null", example = "7", nullable = true)
        Integer observationDays,

        @Schema(description = "분모. 관측 창이 끝난 최초 종료 대화 수(상담원 처리 · 종료 · 비회원 · 근거 미확인 포함)", nullable = true)
        Long maturedTerminalCount,

        @Schema(description = "분자. 분모 중 고객이 마지막 AI 답변으로 해결됐다고 확인했고 상담원 메시지가 없는 대화 수", nullable = true)
        Long confirmedResolutionCount,

        @Schema(description = "0~1 비율, 소수 넷째 자리 반올림. OBSERVED 밖에서는 null", nullable = true)
        BigDecimal rate
    ) {
        public enum Status { DISABLED, BEFORE_EVIDENCE, OBSERVING, NO_ELIGIBLE_TERMINALS, OBSERVED }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Schema(description = "원 대화의 첫 종료 시각(서울 날짜)에 귀속하는 재문의 관측. 저장하지 않는다")
    public record Recontact(

        @Schema(description = "DISABLED: 설정이 꺼져 관측하지 않음(나머지 칸 모두 null) · OBSERVING: 다음 자정 + observationDays일이 조회 시각보다 늦어 "
            + "관측 창이 끝나지 않음(observationDays 만 값) · NO_ELIGIBLE_TERMINALS: 분모 0으로 rate 미산출 · OBSERVED: rate 산출")
        Status status,

        @Schema(description = "관측 창 N(일, N × 24시간). DISABLED 면 null", example = "7", nullable = true)
        Integer observationDays,

        @Schema(description = "분모. 관측 창 전체에서 같은 고객을 식별할 수 있었던 최초 종료 대화 수", nullable = true)
        Long eligibleTerminalCount,

        @Schema(description = "분자. 분모 중 종료 후 관측 창 안에 같은 고객이 새 대화를 접수한 원 대화 수", nullable = true)
        Long recontactedCount,

        @Schema(description = "그 날 관측이 끝난 최초 종료 중 비회원이라 관측 창을 덮지 못해(세션 만료 · 폐기가 창 끝보다 이르거나 세션 기록 없음) 분모에서 뺀 수. "
            + "비회원 세션은 발급 후 7일에 만료하므로 observationDays ≥ 7 이면 비회원은 모두 분모에서 빠진다(회원 기준 재문의율). "
            + "NO_ELIGIBLE_TERMINALS · OBSERVED 에서만 값이고 DISABLED · OBSERVING 이면 null", example = "0", nullable = true)
        Long excludedGuestTerminalCount,

        @Schema(description = "0~1 비율, 소수 넷째 자리 반올림. OBSERVED 밖에서는 null", nullable = true)
        BigDecimal rate
    ) {
        public enum Status { DISABLED, OBSERVING, NO_ELIGIBLE_TERMINALS, OBSERVED }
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
    @Schema(description = "상담 AI 호출 단위 응답 실패 관측. 원장 호출일(called_at의 서울 날짜)에 귀속하며 저장하지 않는다")
    public record AiResponse(

        @Schema(description = "DAY_OPEN: 서울 기준 아직 끝나지 않은 날이라 조회하지 않음 · UNAVAILABLE: 원장 장애 또는 응답 계약 위반 · "
            + "NO_ELIGIBLE_CALLS: 분모 0으로 실패율 미산출 · OBSERVED: 실패율 산출. DAY_OPEN과 UNAVAILABLE은 나머지 칸이 모두 null")
        Status status,

        @Schema(description = "실패율 분자. UNUSABLE · FAILED · TIMEOUT으로 정산된 호출 수", nullable = true)
        Long failureCount,

        @Schema(description = "실패율 분모. 분자에 COMPLETED로 정산된 호출 수를 더한 값", nullable = true)
        Long eligibleCallCount,

        @Schema(description = "0~1 비율, 소수 넷째 자리 반올림. 분모가 0이거나 관측이 없으면 null", nullable = true)
        BigDecimal failureRate,

        @Schema(description = "관측 시각까지 정산되지 않은 호출 수. 분자 · 분모에서 제외", nullable = true)
        Long pendingCount,

        @Schema(description = "전송 전에 종료된 호출 수. 분자 · 분모에서 제외", nullable = true)
        Long notSentCount,

        @Schema(description = "응답 결과를 확인하지 못하고 회수된 호출 수. 분자 · 분모에서 제외", nullable = true)
        Long abandonedCount,

        @Schema(description = "정산 대기(pendingCount > 0)가 남아 이후 조회에서 값이 바뀔 수 있으면 true", nullable = true)
        Boolean provisional,

        @Schema(description = "원장 호출 · 정산의 UTC 관측 제외 경계(조회 시각)", nullable = true)
        Instant observedAt
    ) {
        public enum Status { DAY_OPEN, UNAVAILABLE, NO_ELIGIBLE_CALLS, OBSERVED }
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
