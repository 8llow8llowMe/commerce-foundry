package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

@Schema(description = "상세 이미지 가져오기 작업 등록 요청")
public record Cafe24DetailImageTransferRegisterRequest(

    @Schema(description = "등록된 상품 아이디", example = "7301", type = "string")
    @NotNull(message = MigrationValidationMessage.PRODUCT_ID_REQUIRED)
    @Positive(message = MigrationValidationMessage.PRODUCT_ID_POSITIVE)
    Long productId
) {
}
