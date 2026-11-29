package com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder
@Schema(description = "리포트용 상품 대표 카테고리 한 건")
public record ProductCategoryInternalItem(

    @Schema(description = "상품 아이디", example = "7301")
    String productId,

    @Schema(description = "대표 카테고리 아이디 (product.category_id — 진열 카테고리가 아니다)", example = "1011")
    String categoryId,

    @Schema(description = "대표 카테고리명", example = "저고리")
    String categoryName,

    @Schema(description = "최상위 카테고리 아이디. 대표 카테고리가 최상위면 categoryId 와 같다", example = "1001")
    String rootCategoryId,

    @Schema(description = "최상위 카테고리명", example = "상의")
    String rootCategoryName
) {
}
