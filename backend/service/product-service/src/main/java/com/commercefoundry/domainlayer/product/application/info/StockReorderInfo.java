package com.commercefoundry.domainlayer.product.application.info;

import java.time.Instant;

public final class StockReorderInfo {

    /** 미설정이면 configured=false 이고 나머지 값은 null 이다. */
    public record Setting(long skuId, boolean configured, Integer leadTimeDays, Long incomingQuantity, Instant incomingUpdatedAt, Instant updatedAt) {
    }

    private StockReorderInfo() {
    }
}
