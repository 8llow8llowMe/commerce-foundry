package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

public record PagePublicationAdminResponse(
    @Schema(description = "페이지 아이디", type = "string", example = "4611686018427387904")
    String pageId,
    @Schema(description = "게시한 문서 버전 번호", example = "2")
    int version,
    @Schema(description = "최초 게시 관리자 아이디", type = "string", example = "4611686018427387905")
    String publishedBy,
    @Schema(description = "최초 게시 시각 (UTC)")
    Instant publishedAt
) {
}
