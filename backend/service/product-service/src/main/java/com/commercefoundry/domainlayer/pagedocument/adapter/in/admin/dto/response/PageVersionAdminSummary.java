package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

public record PageVersionAdminSummary(

    @Schema(description = "페이지 아이디", example = "4611686018427387904", type = "string")
    String pageId,

    @Schema(description = "저장 버전 번호", example = "2")
    int version,

    @Schema(description = "저장 당시 제목")
    String title,

    @Schema(description = "문서 스키마 버전", example = "1")
    int schemaVersion,

    @Schema(description = "이 버전을 작성한 관리자 아이디", example = "4611686018427387905", type = "string")
    String authoredBy,

    @Schema(description = "이 버전의 작성 시각 (UTC)")
    Instant createdAt
) {
}
