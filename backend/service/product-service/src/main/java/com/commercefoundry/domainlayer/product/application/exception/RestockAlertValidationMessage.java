package com.commercefoundry.domainlayer.product.application.exception;

public final class RestockAlertValidationMessage {

    public static final String PRODUCT_ID_POSITIVE = "RESTOCK_ALERT_101:productId는 양수여야 합니다.";
    public static final String SKU_ID_POSITIVE = "RESTOCK_ALERT_102:skuId는 양수여야 합니다.";

    private RestockAlertValidationMessage() {
    }
}
