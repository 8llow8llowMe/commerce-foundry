package com.commercefoundry.domainlayer.product.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@Schema(description = "재입고 알림 신청 한 건. 발송 여부 · 수신 동의는 다루지 않는다")
public record RestockAlertResponse(

    @Schema(description = "상품 아이디", example = "4611686018427387904")
    String productId,

    @Schema(description = "SKU 아이디", example = "4611686018427387905")
    String skuId,

    @Schema(description = "신청 시각 (UTC)")
    Instant subscribedAt
) {
}
