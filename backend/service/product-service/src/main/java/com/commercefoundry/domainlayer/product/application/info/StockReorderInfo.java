package com.commercefoundry.domainlayer.product.application.info;

import java.time.Instant;

public final class StockReorderInfo {

    /** 미설정이면 configured=false 이고 나머지 값은 null 이다. */
    public record Setting(long skuId, boolean configured, Integer leadTimeDays, Long incomingQuantity, Instant incomingUpdatedAt, Instant updatedAt) {
    }

    /** 재계산 한 번의 결과. 다른 인스턴스가 계산 중이거나 더 새 스냅숏이 있으면 replaced=false 이고 스냅숏은 그대로다. */
    public record Recalculation(Instant calculatedAt, boolean replaced, int skuCount, SkipReason skipReason) {
    }

    public enum SkipReason {
        NONE,
        BUSY,
        STALE
    }

    private StockReorderInfo() {
    }
}
