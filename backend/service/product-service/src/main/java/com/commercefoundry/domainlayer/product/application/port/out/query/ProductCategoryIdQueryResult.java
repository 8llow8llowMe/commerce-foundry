package com.commercefoundry.domainlayer.product.application.port.out.query;

/**
 * 상품의 대표 카테고리({@code product.category_id}) 한 쌍. 진열 카테고리({@code product_category})가 아니다.
 * 리포트용 대표 카테고리 벌크 조회(#220 PR2)가 상품 본문 · 큰 컬럼 없이 두 컬럼만 읽는다.
 */
public record ProductCategoryIdQueryResult(long productId, long categoryId) {
}
