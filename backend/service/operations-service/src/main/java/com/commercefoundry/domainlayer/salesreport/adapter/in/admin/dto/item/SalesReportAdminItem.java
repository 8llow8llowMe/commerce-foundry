package com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.item;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;

@Schema(description = "매출 리포트 목록 항목 — 리포트 내용은 상세에서 본다")
public record SalesReportAdminItem(
    @Schema(description = "리포트 아이디", example = "4611686018427387904")
    String reportId,

    @Schema(description = "기간 단위 (DAILY 일간 · WEEKLY 주간 · MONTHLY 월간)",
        example = "{\"code\":\"DAILY\",\"name\":\"일간\",\"description\":\"하루치 매출입니다.\"}")
    CodeNameDescriptionMetadata periodType,

    @Schema(description = "기간 시작일 (포함, 매장 시간대)", example = "2026-11-28")
    LocalDate startDate,

    @Schema(description = "기간 종료일 (포함, 매장 시간대)", example = "2026-11-28")
    LocalDate endDate,

    @Schema(description = "생성 방식 (SCHEDULED 정기 생성 · REQUESTED 요청 생성)",
        example = "{\"code\":\"REQUESTED\",\"name\":\"요청 생성\",\"description\":\"운영자가 요청해 만들었습니다.\"}")
    CodeNameDescriptionMetadata source,

    @Schema(description = "리포트를 만든 작업 아이디. 없으면 null", example = "4611686018427387905", nullable = true)
    String jobId,

    @Schema(description = "리포트 정의 버전", example = "v1")
    String definitionVersion,

    @Schema(description = "리포트를 만든 시각 (UTC, ISO-8601)", example = "2026-11-28T22:00:00Z")
    Instant generatedAt
) {
}
