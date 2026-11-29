package com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.custom;

import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesClaimCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesGroupQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesProductQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesRefundQueryResult;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/** 리포트용 주문 매출 집계 (#220) — 결제 반영 기록 · 주문 · 주문 항목 · 클레임의 엔티티 조인 집계. 쓰기 저장소와 분리한 읽기 전용 저장소다. */
public interface OrderSalesSummaryCustomRepository {

    List<OrderSalesGroupQueryResult> findPaidOrderGroups(Instant from, Instant to);

    List<OrderSalesRefundQueryResult> findRecordedRefunds(Instant from, Instant to);

    List<OrderSalesClaimCountQueryResult> findClaimOrderCounts(Instant from, Instant to);

    List<OrderSalesProductQueryResult> findProducts(Instant from, Instant to, CurrencyCode currency, int limit);
}
