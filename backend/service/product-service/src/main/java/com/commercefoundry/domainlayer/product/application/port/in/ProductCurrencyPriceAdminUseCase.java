package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCurrencyPricesAdminResponse;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;

/**
 * 어드민 추가 통화 가격 조회 · 병합 편집 (#20 B2, {@code usd-pricing-guide.md} §7-2). 기능 플래그
 * {@code additional-currency-pricing.admin-edit-enabled} 가 꺼져 있으면 두 기능 모두 409 {@code PRODUCT_PRICE_001} 이다.
 */
public interface ProductCurrencyPriceAdminUseCase {

    /** 없거나 삭제된 상품은 404 {@code PRODUCT_001} 이다. */
    ProductCurrencyPricesAdminResponse getCurrencyPrices(long productId);

    /**
     * 요청에 없는 통화 · SKU 는 보존한다. 버전 불일치 409 {@code PRODUCT_010}, 기준통화 편집 400 {@code PRODUCT_PRICE_002},
     * 소속 밖 SKU 400 {@code PRODUCT_PRICE_003}, 지원 SKU 0개 400 {@code PRODUCT_PRICE_004}, 가격 규칙 400 {@code PRODUCT_PRICE_005} 이다.
     * 성공하면 바뀐 행이 없어도 상품 버전이 1 오른다.
     */
    ProductCurrencyPricesAdminResponse updateCurrencyPrices(ProductCurrencyPricesUpdateCommand command);
}
