package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record Cafe24PreflightRegisterRequest(
    @Schema(description = "상품 CSV 한 개를 검사할 때의 소문자 UUIDv7. 두 파일 형태에서는 보내지 않습니다")
    String sourceId,

    @Schema(description = "입력 CSV 공통 인코딩", allowableValues = {"UTF_8", "MS949"})
    @NotNull(message = MigrationValidationMessage.ENCODING_REQUIRED)
    Cafe24PreflightEncoding encoding,

    @Schema(description = "합성 상품·SKU CSV 두 개를 검사할 때의 파일 식별자")
    @Valid Files files
) {

    @JsonIgnore
    @Schema(hidden = true)
    @AssertTrue(message = MigrationValidationMessage.SOURCE_ID_REQUIRED)
    public boolean isSourceSelectionValid() {
        return files == null ? sourceId != null && !sourceId.isBlank() : sourceId == null;
    }

    public record Files(
        @Schema(description = "사전 배치한 상품 CSV의 소문자 UUIDv7")
        @NotBlank(message = MigrationValidationMessage.SOURCE_ID_REQUIRED) String productSourceId,
        @Schema(description = "사전 배치한 합성 SKU CSV의 소문자 UUIDv7")
        @NotBlank(message = MigrationValidationMessage.SOURCE_ID_REQUIRED) String skuSourceId
    ) {
    }
}
