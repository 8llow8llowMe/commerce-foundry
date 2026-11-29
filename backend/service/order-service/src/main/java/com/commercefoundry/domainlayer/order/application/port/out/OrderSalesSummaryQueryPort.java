package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesClaimCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesGroupQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesProductQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesRefundQueryResult;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/**
 * 리포트용 주문 매출 집계 (#220, {@code order-flow-guide.md} §2-6) — 대상 주문(코호트)은 {@code order_payment.result = PAID} 이고
 * {@code approved_at ∈ [from, to)} 인 결제 반영 기록의 주문이다. 현재 주문 상태로 거르지 않는다. 모든 질의는 DB 에서 합산하고 엔티티를 올리지 않는다.
 *
 * <p>합계가 long 범위를 넘으면 {@code ORDER_060} 으로 실패한다. 한 스냅숏으로 읽으려면 호출자가 같은 읽기 트랜잭션에서 부른다.
 */
public interface OrderSalesSummaryQueryPort {

    /** (주문 통화, 배송 범위)별 코호트 주문 수와 주문 스냅숏 금액 합 — 통화 · 배송 범위 코드 오름차순. */
    List<OrderSalesGroupQueryResult> findPaidOrderGroups(Instant from, Instant to);

    /** 코호트 주문 클레임 중 환불이 기록된 것의 예상 환불액 합 — (주문 통화, 배송 범위, 환불 통화)별. */
    List<OrderSalesRefundQueryResult> findRecordedRefunds(Instant from, Instant to);

    /** 코호트 주문 중 거절이 아닌 클레임이 있는 주문 수 — (주문 통화, 배송 범위, 클레임 유형)별. */
    List<OrderSalesClaimCountQueryResult> findClaimOrderCounts(Instant from, Instant to);

    /**
     * 코호트 주문 항목 중 줄 통화가 {@code currency} 인 것의 상품별 합 — 줄 금액 합 내림차순 · 상품 아이디 오름차순으로 최대 {@code limit} 행.
     * 통화마다 따로 부른다 — 원 · 센트 금액을 한 정렬에 섞으면 상한에서 USD 행이 체계적으로 먼저 빠진다.
     */
    List<OrderSalesProductQueryResult> findProducts(Instant from, Instant to, CurrencyCode currency, int limit);
}
