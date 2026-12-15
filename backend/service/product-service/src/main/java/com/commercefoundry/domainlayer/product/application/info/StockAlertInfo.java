package com.commercefoundry.domainlayer.product.application.info;

import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.StockAlertThresholdBasis;
import java.time.Instant;
import java.util.List;

public final class StockAlertInfo {

    /** 미설정이면 enabled=false, 기준 null, 판매 속도 opt-in false 다. */
    public record Policy(long skuId, boolean enabled, Long thresholdQuantity, boolean velocityThresholdEnabled, Instant updatedAt) {
    }

    /**
     * thresholdQuantity 는 판정에 쓴 적용 기준이다. opt-in 하지 않았거나 신선한 재주문 스냅숏이 없으면 고정 기준과 같다.
     * velocityThresholdQuantity 는 opt-in 이고 신선한 스냅숏에 재주문 시점 수량이 있을 때만 값이 있다.
     */
    public record LowStock(
        long skuId, long productId, String productName, String optionValueKey, long availableQuantity,
        long thresholdQuantity, long configuredThresholdQuantity, Long velocityThresholdQuantity, StockAlertThresholdBasis thresholdBasis,
        boolean productVisible, SaleStatus productSaleStatus, SaleStatus skuSaleStatus, Instant policyUpdatedAt
    ) {
    }

    public record Scan(List<LowStock> contents, boolean hasNext, Long nextAfterSkuId) {
    }

    private StockAlertInfo() {
    }
}
