package com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

@Schema(description = "완료 기간의 정기 매출 리포트 저장 및 작업 상태")
public record SalesReportObservationResponse(
    @Schema(description = "기간 단위", example = "{\"code\":\"DAILY\",\"name\":\"일간\",\"description\":\"하루치 매출입니다.\"}")
    CodeNameDescriptionMetadata periodType,

    @Schema(description = "기간 시작일 (포함, 매장 시간대)", example = "2026-11-16")
    LocalDate startDate,

    @Schema(description = "기간 종료일 (포함, 매장 시간대)", example = "2026-11-16")
    LocalDate endDate,

    @Schema(description = "저장 근거에 따른 상태 (GENERATED · SOURCE_UNAVAILABLE · IN_PROGRESS · FINISHED_WITHOUT_REPORT · NOT_RUN)")
    CodeNameDescriptionMetadata status,

    @Schema(description = "저장한 정기 리포트 아이디 (GENERATED)", example = "4611686018427387904", nullable = true)
    String reportId,

    @Schema(description = "상태 근거의 작업 아이디. SOURCE_UNAVAILABLE에서는 집계 작업, 그 밖에는 정기 생성 작업", example = "4611686018427387905", nullable = true)
    String jobId,

    @Schema(description = "저장된 원천 실패의 집계 대상 날짜 (SOURCE_UNAVAILABLE)", example = "2026-11-16", nullable = true)
    LocalDate sourceFailureDate
) {
}
