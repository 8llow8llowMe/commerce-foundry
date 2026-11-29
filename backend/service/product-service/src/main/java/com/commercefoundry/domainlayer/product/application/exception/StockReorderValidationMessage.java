package com.commercefoundry.domainlayer.product.application.exception;

public final class StockReorderValidationMessage {

    public static final String SKU_ID_POSITIVE = "STOCK_REORDER_101:skuId는 양수여야 합니다.";
    public static final String LEAD_TIME_RANGE = "STOCK_REORDER_102:leadTimeDays는 1~365이어야 합니다.";
    public static final String INCOMING_NON_NEGATIVE = "STOCK_REORDER_103:incomingQuantity는 0 이상이어야 합니다.";
    public static final String PAGE_NON_NEGATIVE = "STOCK_REORDER_104:page는 0 이상이어야 합니다.";
    public static final String SIZE_RANGE = "STOCK_REORDER_105:size는 1~100이어야 합니다.";

    private StockReorderValidationMessage() {
    }
}
