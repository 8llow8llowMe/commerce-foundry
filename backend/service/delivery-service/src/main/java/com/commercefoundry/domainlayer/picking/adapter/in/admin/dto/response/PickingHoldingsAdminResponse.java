package com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "주문별로 담긴 열린 출고 묶음")
public record PickingHoldingsAdminResponse(
    @Schema(description = "요청한 주문 전부를 요청 순서대로(같은 주문은 처음 나온 자리에 한 번) 담은 목록")
    List<Holding> holdings
) {
    public record Holding(
        @Schema(description = "주문 식별자", example = "4611686018427387905")
        String orderId,

        @Schema(description = "이 주문을 담은 열린 출고 묶음 식별자 — 담긴 묶음이 없으면 null(닫힌 묶음에만 있었거나 담긴 적이 없거나 없는 주문)",
            nullable = true, example = "4611686018427387904")
        String batchId
    ) { }
}
