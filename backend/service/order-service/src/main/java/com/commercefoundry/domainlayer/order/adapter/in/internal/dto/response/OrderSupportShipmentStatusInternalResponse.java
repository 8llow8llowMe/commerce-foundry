package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record OrderSupportShipmentStatusInternalResponse(

    @Schema(description = "주문 상태 코드", example = "SHIPPING")
    String status
) {
}
