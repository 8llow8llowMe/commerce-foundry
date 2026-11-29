package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.shared.commerce.Money;

/**
 * 리포트용 주문 매출 집계 (#220) — 결제 승인 코호트 주문 항목의 (상품, 줄 통화)별 합. {@code productName} 은 그 묶음에서 가장 최근(아이디가 가장 큰)
 * 주문 항목의 주문 시점 상품명이다. 주문 식별자는 담지 않는다.
 */
public record OrderSalesProductQueryResult(long productId, String productName, long quantity, Money lineAmount, long orderCount) {
}
