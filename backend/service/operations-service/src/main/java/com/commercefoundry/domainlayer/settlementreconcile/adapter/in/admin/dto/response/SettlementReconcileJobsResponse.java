package com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

public record SettlementReconcileJobsResponse(
    @Schema(description = "등록한 작업 목록. 최신 묶음이 먼저다. 진행 · 결과는 작업 조회 API 로 본다")
    List<Job> jobs,

    @Schema(description = "요청 기간의 전체 일수 (시작 · 종료 포함)", example = "90")
    int dayCount
) {
    public record Job(
        @Schema(description = "작업 식별자. 작업 조회 API 의 경로에 쓴다", example = "1024")
        String jobId,

        @Schema(type = "string", format = "date", description = "이 작업이 맡은 첫 PG 매출일", example = "2026-11-23")
        LocalDate from,

        @Schema(type = "string", format = "date", description = "이 작업이 맡은 마지막 PG 매출일", example = "2026-11-29")
        LocalDate to
    ) {
    }
}
