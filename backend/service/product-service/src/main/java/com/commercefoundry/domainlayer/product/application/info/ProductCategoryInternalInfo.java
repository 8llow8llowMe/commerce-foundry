package com.commercefoundry.domainlayer.product.application.info;

/**
 * 리포트용 상품 대표 카테고리 한 건(#220 PR2). 대표 카테고리는 {@code product.category_id} 이고 진열 카테고리({@code product_category})가 아니다.
 *
 * @param rootCategoryId 대표 카테고리에서 상위를 따라 올라간 맨 위. 대표 카테고리가 최상위면 자기 자신이다
 */
public record ProductCategoryInternalInfo(long productId, long categoryId, String categoryName, long rootCategoryId, String rootCategoryName) {
}
