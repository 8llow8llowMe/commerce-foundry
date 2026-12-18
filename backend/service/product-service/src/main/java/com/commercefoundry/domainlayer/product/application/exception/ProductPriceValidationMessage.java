package com.commercefoundry.domainlayer.product.application.exception;

/**
 * 추가 통화 가격 편집 요청 검증 (#20 B2). version 은 {@link ProductEditValidationMessage#VERSION_REQUIRED_OR_MIN}, 경로 상품 아이디는
 * {@link ProductValidationMessage#ID_POSITIVE} 를 재사용한다. 금액은 통화의 최소 화폐 단위 정수다(USD 는 센트).
 */
public final class ProductPriceValidationMessage {
    public static final String CURRENCY_PRICES = "PRODUCT_PRICE_101:편집할 통화를 하나 이상 보내 주세요.";
    public static final String SALE_PRICE = "PRODUCT_PRICE_102:판매가는 0~100000000 의 정수 필수입니다.";
    public static final String LIST_PRICE = "PRODUCT_PRICE_103:정가는 0~100000000 의 정수입니다.";
    public static final String SKU_AMOUNTS = "PRODUCT_PRICE_104:SKU 추가금은 100개까지, SKU 아이디는 양수로 보내 주세요.";
    public static final String SKU_AMOUNT = "PRODUCT_PRICE_105:SKU 추가금은 0~100000000 의 정수입니다.";

    private ProductPriceValidationMessage() {
    }
}
