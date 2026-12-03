package com.commercefoundry.domainlayer.product.application.port.out.query;

/** 재고와 판매 상태를 만족하는 시장 상품이 직접 진열된 카테고리의 가격 검증 결과. */
public record DirectCategoryAvailability(long categoryId, boolean hasInvalidPrice) {}
