package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.ShippingScope;

/**
 * 리포트용 주문 매출 집계 (#220) — 결제 승인 코호트 주문의 클레임 중 환불이 기록된 것({@code Claim#refundRecordedStatuses()})의 예상 환불액 합.
 * (주문 통화, 배송 범위, 환불 통화)별 한 행이다. 정상이면 환불 통화는 주문 통화와 같다 — 다르거나 null 이면 Processor 가 집계 전체를 실패시킨다.
 */
public record OrderSalesRefundQueryResult(CurrencyCode orderCurrency, ShippingScope shippingScope, CurrencyCode refundCurrency, long refundedAmount) {
}
