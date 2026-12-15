package com.commercefoundry.domainlayer.product.domain.model;

import java.time.Instant;

/**
 * SKU별 품절 임박 기준. 재고 수량과 독립이며, 행이 없으면 점검하지 않는다.
 *
 * <p>{@code velocityThresholdEnabled} 는 판매 속도 기준 opt-in 이다(#229 B안). 켜면 적용 기준이
 * max(고정 기준, 재주문 추천 스냅숏의 재주문 시점 수량)이 된다 — 판정은 목록 조회가 하고, 이 값은 켜짐 여부만 담는다.
 */
public record StockAlertPolicy(long skuId, long thresholdQuantity, boolean velocityThresholdEnabled, Instant updatedAt) {

    public StockAlertPolicy {
        if (skuId <= 0 || thresholdQuantity < 0) {
            throw new IllegalArgumentException("SKU 아이디는 양수이고 기준 수량은 0 이상이어야 합니다.");
        }
    }

    public static StockAlertPolicy configure(long skuId, long thresholdQuantity, boolean velocityThresholdEnabled) {
        return new StockAlertPolicy(skuId, thresholdQuantity, velocityThresholdEnabled, null);
    }

    /**
     * 기준 수량을 교체한다. 판매 속도 opt-in 은 값이 오면 그 값, null 이면 기존 정책 값을 유지한다(기존 정책이 없으면 꺼짐).
     * 기준 수량만 다시 저장하는 화면이 opt-in 을 풀지 않게 하는 규칙이다.
     */
    public static StockAlertPolicy configure(long skuId, long thresholdQuantity, Boolean velocityThresholdEnabled, StockAlertPolicy current) {
        boolean enabled = velocityThresholdEnabled != null ? velocityThresholdEnabled : current != null && current.velocityThresholdEnabled();
        return configure(skuId, thresholdQuantity, enabled);
    }
}
