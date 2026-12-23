package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "상세 이미지 반영 작업 등록 응답")
public record Cafe24DetailImageApplyRegisteredResponse(

    @Schema(description = "작업 아이디", example = "4611686018427387906")
    String jobId
) {
}
