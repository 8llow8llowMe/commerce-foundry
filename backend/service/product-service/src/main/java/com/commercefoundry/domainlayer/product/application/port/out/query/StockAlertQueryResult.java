package com.commercefoundry.domainlayer.product.application.port.out.query;

import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import java.time.Instant;

/**
 * 어드민 품절 임박 목록 한 행. JOIN이 SKU당 한 행만 생성한다.
 *
 * <p>thresholdQuantity 는 조회 조건에 쓴 적용 기준(판매 속도 기준을 쓰지 않으면 고정 기준과 같다), configuredThresholdQuantity 는 저장된 고정 기준,
 * velocityThresholdQuantity 는 opt-in SKU 의 신선한 재주문 시점 수량(없으면 null)이다.
 */
public record StockAlertQueryResult(
    long skuId, long productId, String productName, String optionValueKey, long availableQuantity,
    long thresholdQuantity, long configuredThresholdQuantity, Long velocityThresholdQuantity,
    boolean productVisible, SaleStatus productSaleStatus, SaleStatus skuSaleStatus, Instant policyUpdatedAt
) {
}
