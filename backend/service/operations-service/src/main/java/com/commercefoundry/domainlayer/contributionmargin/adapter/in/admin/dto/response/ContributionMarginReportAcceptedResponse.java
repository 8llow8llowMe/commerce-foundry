package com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@Schema(description = "공헌이익 리포트 작업 접수")
public record ContributionMarginReportAcceptedResponse(
    @Schema(description = "기존 작업 상세에서 조회할 작업 아이디", example = "4611686018427387904")
    String jobId,

    @Schema(description = "승인 코호트 시작 시각(포함, UTC)", example = "2026-11-01T00:00:00Z")
    Instant from,

    @Schema(description = "승인 코호트 종료 시각(미포함, UTC)", example = "2026-12-01T00:00:00Z")
    Instant to,

    @Schema(description = "판매 통화 코드. 전체 통화면 null", example = "KRW", nullable = true)
    String currency
) {
}
