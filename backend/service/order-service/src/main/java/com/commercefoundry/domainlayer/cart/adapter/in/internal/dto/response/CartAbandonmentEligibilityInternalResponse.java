package com.commercefoundry.domainlayer.cart.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record CartAbandonmentEligibilityInternalResponse(
    @Schema(description = "요청한 장바구니 회차가 조회 시점에 유효한지 여부")
    boolean eligible
) {
}
