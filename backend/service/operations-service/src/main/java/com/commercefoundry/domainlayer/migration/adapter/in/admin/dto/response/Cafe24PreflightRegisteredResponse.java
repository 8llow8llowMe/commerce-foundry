package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record Cafe24PreflightRegisteredResponse(
    @Schema(description = "사전 검증 작업 아이디")
    String jobId
) {
}
