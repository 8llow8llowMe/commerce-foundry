package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@Schema(description = "SKU 재주문 설정. 미설정은 configured=false")
public record SkuReorderSettingResponse(

    @Schema(description = "SKU 아이디", example = "4611686018427387904")
    String skuId,

    @Schema(description = "설정 여부")
    boolean configured,

    @Schema(description = "납기(일). 미입력이면 null — 기본 납기를 쓴다", nullable = true)
    Integer leadTimeDays,

    @Schema(description = "입고 예정 수량. 모르면 null", nullable = true)
    Long incomingQuantity,

    @Schema(description = "입고 예정 수량을 마지막으로 바꾼 시각. 수량이 없으면 null", nullable = true)
    Instant incomingUpdatedAt,

    @Schema(description = "마지막 설정 시각. 미설정이면 null", nullable = true)
    Instant updatedAt
) {
}
