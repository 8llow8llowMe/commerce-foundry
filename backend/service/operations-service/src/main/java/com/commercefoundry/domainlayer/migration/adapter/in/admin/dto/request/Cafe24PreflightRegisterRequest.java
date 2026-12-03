package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record Cafe24PreflightRegisterRequest(
    @Schema(description = "비공개 영역에 사전 배치한 CSV의 소문자 UUIDv7")
    @NotBlank(message = MigrationValidationMessage.SOURCE_ID_REQUIRED)
    String sourceId,

    @Schema(description = "입력 CSV 인코딩", allowableValues = {"UTF_8", "MS949"})
    @NotNull(message = MigrationValidationMessage.ENCODING_REQUIRED)
    Cafe24PreflightEncoding encoding
) {
}
