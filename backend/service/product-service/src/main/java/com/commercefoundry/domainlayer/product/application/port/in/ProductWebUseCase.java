package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductDetailResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductListItemResponse;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.persistence.dto.SliceResponse;

public interface ProductWebUseCase {

    /**
     * 고객 상품 목록. 숨긴 상품은 빠지고 판매 종료 상품은 포함한다.
     *
     * @param keyword 상품명 검색어 — 국문명 또는 영문명 부분 일치(대소문자 무시). null · 공백뿐이면 조건 없음
     * @param categoryId 하위 카테고리를 포함해 거른다. null 이면 전체, 없는 아이디면 빈 목록
     */
    SliceResponse<ProductListItemResponse> searchProducts(String keyword, Long categoryId, ProductSortType sortType, int page, int size);

    /**
     * 고객 상품 목록(#20 C2). {@code currency} 가 null 이면 {@link #searchProducts(String, Long, ProductSortType, int, int)} 와 같다 — 지금 응답 그대로다.
     *
     * @param currency 고객이 고른 통화 원문. 보내면 {@code store.selectable-currencies} 에 있는 {@code CurrencyCode} 이름과 정확히 같아야 하고 아니면
     *                 {@code PRODUCT_009}(400) 이다. 그 통화로 파는 상품만(같은 통화 상세가 404 가 아닌 상품) 그 통화 가격으로 담고, 가격 정렬은 그 통화 기본 판매가다
     */
    SliceResponse<ProductListItemResponse> searchProducts(String keyword, Long categoryId, ProductSortType sortType, int page, int size, String currency);

    /** 고객 상품 상세(통화 미지정). 없거나 숨긴 상품은 {@code PRODUCT_001}(404) 이다. {@code getProduct(productId, null)} 과 같다. */
    ProductDetailResponse getProduct(long productId);

    /**
     * 고객 상품 상세. 없거나 숨긴 상품은 {@code PRODUCT_001}(404) 이다.
     *
     * @param currency 고객이 고른 통화 원문(#20 C1). null 이면 미지정 — 지금 응답 그대로다. 보내면 {@code store.selectable-currencies} 에 있는
     *                 {@code CurrencyCode} 이름과 정확히 같아야 하고 아니면 {@code PRODUCT_009}(400), 그 통화 상품 가격이 없으면 {@code PRODUCT_001}(404) 이다
     */
    ProductDetailResponse getProduct(long productId, String currency);
}
