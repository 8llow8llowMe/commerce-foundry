package com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.JsonNode;

@Schema(description = "매출 리포트 상세")
public record SalesReportAdminResponse(
    @Schema(description = "리포트 아이디", example = "4611686018427387904")
    String reportId,

    @Schema(description = "기간 단위 (DAILY 일간 · WEEKLY 주간 · MONTHLY 월간)",
        example = "{\"code\":\"WEEKLY\",\"name\":\"주간\",\"description\":\"월요일부터 일요일까지의 매출입니다.\"}")
    CodeNameDescriptionMetadata periodType,

    @Schema(description = "기간 시작일 (포함, 매장 시간대)", example = "2026-11-16")
    LocalDate startDate,

    @Schema(description = "기간 종료일 (포함, 매장 시간대)", example = "2026-11-22")
    LocalDate endDate,

    @Schema(description = "생성 방식 (SCHEDULED 정기 생성 · REQUESTED 요청 생성)",
        example = "{\"code\":\"SCHEDULED\",\"name\":\"정기 생성\",\"description\":\"정해 둔 일정에 맞춰 자동으로 만들었습니다.\"}")
    CodeNameDescriptionMetadata source,

    @Schema(description = "리포트를 만든 작업 아이디. 없으면 null", example = "4611686018427387905", nullable = true)
    String jobId,

    @Schema(description = "리포트 정의 버전 — 신규 v2는 일별 순매출 포함, 기존 v1은 일별 순매출 없음", example = "v2")
    String definitionVersion,

    @Schema(description = "리포트를 만든 시각 (UTC, ISO-8601)", example = "2026-11-23T22:30:00Z")
    Instant generatedAt,

    @Schema(description = "화면에 함께 보여 줄 안내 문구 (결제일 기준 · 늦은 취소 · 반품 · 상품명 · 카테고리 기준 등)")
    List<String> notices,

    @Schema(
        description = "리포트 내용 — 만들 때 저장한 그대로다. 통화별(currencies) 주문 수 · 결제 금액 · 환불 · 순매출 · 객단가 · 취소율 · 반품률 · 국내/해외 · 직전 기간 대비 증감 · "
            + "상위 상품 10개 · 최상위 카테고리별 합 · 결제수단별 승인 건수와 승인 원금, 매출 기록이 없는 날짜(missingDates) · 상품이 잘린 날짜(truncatedDates) · 안내 문구(notices). "
            + "v2는 통화별 일별 순매출(dailyNetSales: date, netAmount)을 날짜 오름차순으로 담는다. 일별 요약이 없는 날짜에는 항목이 없다. "
            + "금액은 최소 화폐 단위 정수(KRW 원 · USD 센트)이고 통화를 섞지 않는다. 주문번호 · 고객 정보는 없다",
        type = "object"
    )
    JsonNode result,

    @Schema(description = "저장 집계에서 선택한 AI 요약. 검증된 요약이 있으면 제공하며, 없으면 필드가 생략됩니다")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    AiSummary aiSummary
) {

    @Schema(description = "매출 리포트 AI 요약")
    public record AiSummary(
        @Schema(description = "저장 집계 기준으로 작성된 요약 문구 3~5개")
        List<String> lines
    ) {
    }

    @Schema(description = "매출 리포트 생성 접수")
    public record Accepted(
        @Schema(description = "리포트를 만드는 작업 아이디 — 작업 상세(/api/v1/admin/jobs/{jobId})로 진행을 본다", example = "4611686018427387905")
        String jobId,

        @Schema(description = "기간 단위", example = "{\"code\":\"WEEKLY\",\"name\":\"주간\",\"description\":\"월요일부터 일요일까지의 매출입니다.\"}")
        CodeNameDescriptionMetadata periodType,

        @Schema(description = "확정한 기간 시작일 (포함, 매장 시간대)", example = "2026-11-16")
        LocalDate startDate,

        @Schema(description = "확정한 기간 종료일 (포함, 매장 시간대)", example = "2026-11-22")
        LocalDate endDate
    ) {
    }
}
