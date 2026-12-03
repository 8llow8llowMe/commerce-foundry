package com.commercefoundry.domainlayer.product.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record CategoryAvailabilityResponse(
    @Schema(description = "공개 카테고리 ID", example = "101") String categoryId,
    @Schema(description = "해당 카테고리의 SHOP 검색 범위에 요청 시장에서 판매 가능한 상품이 있는지 여부", example = "true")
    boolean hasSellableProducts
) {}
