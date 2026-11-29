package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.ShippingScope;

/**
 * 리포트용 주문 매출 집계 (#220) — 결제 승인 코호트 주문 중 거절(REJECTED)이 아닌 {@code type} 클레임이 하나라도 있는 주문 수(주문 기준 distinct).
 * (주문 통화, 배송 범위, 클레임 유형)별 한 행이다.
 */
public record OrderSalesClaimCountQueryResult(CurrencyCode currency, ShippingScope shippingScope, Claim.Type type, long orderCount) {
}
