package com.commercefoundry.domainlayer.order.application.command;

import java.time.Instant;

/** 리포트용 주문 매출 집계 (#220) — 결제 승인 시각 UTC 반열린 구간 {@code [from, to)}. 기간 검증은 {@code OrderSalesSummaryProcessor} 가 한다. */
public record OrderSalesSummaryCommand(Instant from, Instant to) {
}
