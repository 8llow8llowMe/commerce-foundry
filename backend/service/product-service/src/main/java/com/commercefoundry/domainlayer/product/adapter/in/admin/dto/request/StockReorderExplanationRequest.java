package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.product.adapter.support.StockReorderStringDeserializer;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderValidationMessage;
import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import tools.jackson.databind.annotation.JsonDeserialize;

public record StockReorderExplanationRequest(
    @Schema(description = "추천 SKU 아이디", type = "string", example = "4611686018427387904")
    @JsonDeserialize(using = StockReorderStringDeserializer.class)
    @NotNull(message = StockReorderValidationMessage.SKU_ID_POSITIVE)
    @Pattern(regexp = "[1-9][0-9]{0,18}", message = StockReorderValidationMessage.SKU_ID_POSITIVE)
    @DecimalMax(value = "9223372036854775807", message = StockReorderValidationMessage.SKU_ID_POSITIVE)
    String skuId,

    @Schema(description = "추천 목록의 계산 시각", example = "2026-12-04T00:00:00Z")
    @JsonDeserialize(using = StockReorderStringDeserializer.class)
    @NotNull(message = StockReorderValidationMessage.CALCULATED_AT_REQUIRED)
    String calculatedAt
) {
    @JsonIgnore
    @AssertTrue(message = StockReorderValidationMessage.CALCULATED_AT_INVALID)
    public boolean isCalculatedAtValid() {
        if (calculatedAt == null) {
            return true;
        }
        try {
            return Instant.parse(calculatedAt).getNano() % 1_000 == 0;
        } catch (DateTimeParseException invalid) {
            return false;
        }
    }
}
