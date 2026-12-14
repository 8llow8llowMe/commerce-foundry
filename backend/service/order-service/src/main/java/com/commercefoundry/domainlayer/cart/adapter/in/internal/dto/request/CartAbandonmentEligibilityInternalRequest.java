package com.commercefoundry.domainlayer.cart.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.cart.application.exception.CartValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record CartAbandonmentEligibilityInternalRequest(
    @Schema(description = "조회할 회원의 양의 64비트 정수 ID", example = "101")
    @NotNull(message = CartValidationMessage.MEMBER_ID_REQUIRED)
    @Pattern(regexp = "[1-9][0-9]{0,18}", message = CartValidationMessage.MEMBER_ID_INVALID)
    @DecimalMax(value = "9223372036854775807", message = CartValidationMessage.MEMBER_ID_INVALID)
    String memberId,

    @Schema(description = "이탈 이벤트의 장바구니 회차 UUID", example = "00000000-0000-4000-8000-000000000001")
    @NotNull(message = CartValidationMessage.EXPECTED_GENERATION_REQUIRED)
    @Pattern(regexp = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
        message = CartValidationMessage.EXPECTED_GENERATION_INVALID)
    String expectedGeneration
) {
}
