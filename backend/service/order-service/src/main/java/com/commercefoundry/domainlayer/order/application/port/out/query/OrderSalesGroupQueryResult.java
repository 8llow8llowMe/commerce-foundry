package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.shared.commerce.ShippingScope;

/**
 * 리포트용 주문 매출 집계 (#220) — 결제 승인 코호트 주문의 (주문 통화, 배송 범위)별 주문 수와 주문 스냅숏 금액 합. 금액 통화는 모두 {@code currency} 다.
 * 주문 식별자는 담지 않는다.
 */
public record OrderSalesGroupQueryResult(
    CurrencyCode currency, ShippingScope shippingScope, long paidOrderCount, Money itemsAmount, Money shippingFeeAmount, Money grossAmount
) {
}
