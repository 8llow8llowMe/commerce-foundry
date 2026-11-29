package com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto;

import java.util.List;

/**
 * product-service {@code GET /internal/v1/products/categories?ids=} 의 {@code dataBody} (#220 PR2). 아이디는 문자열이다.
 * 없는 상품 · 카테고리 경로를 풀지 못한 상품은 응답에서 빠진다.
 */
public record ProductCategoryInternalResponse(
    List<Item> products
) {

    public record Item(
        String productId,

        String categoryId,

        String categoryName,

        String rootCategoryId,

        String rootCategoryName
    ) {
    }
}
