package com.commercefoundry.domainlayer.salesreport.application.port.out.query;

/**
 * product-service 가 지금 가진 상품의 대표 카테고리와 최상위 카테고리 (#220 PR2). 응답에 없는 상품은 호출하는 쪽이 미분류로 묶는다.
 */
public record ProductCategoryQueryResult(long productId, long categoryId, String categoryName, long rootCategoryId, String rootCategoryName) {
}
