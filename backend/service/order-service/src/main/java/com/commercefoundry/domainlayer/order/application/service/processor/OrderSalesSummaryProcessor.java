package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.OrderSalesSummaryCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderSalesSummaryInfo;
import com.commercefoundry.domainlayer.order.application.port.out.OrderSalesSummaryQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesClaimCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesGroupQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesProductQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesRefundQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.shared.commerce.ShippingScope;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리포트용 주문 매출 집계 (#220, {@code order-flow-guide.md} §2-6) — 정의 v1. operations-service 가 하루 단위로 불러 일별 요약에 쌓는다.
 *
 * <p>대상 주문(코호트)은 결제 승인 시각({@code order_payment.approved_at}, result = PAID)이 {@code [from, to)} 인 주문이다. 현재 주문 상태로 거르지 않는다 —
 * 결제 뒤 배송 · 구매 확정 · 취소로 넘어간 주문도 그날 매출이다. 금액은 주문 스냅숏이고 통화별로 따로 둔다(환산 없음).
 * 환불 · 취소 · 반품은 이 코호트 주문에 지금까지 쌓인 클레임이라, 나중에 클레임이 생기면 같은 과거 구간의 수치가 바뀔 수 있다.
 *
 * <p>네 질의(그룹 · 환불 · 클레임 주문 수 · 상품)를 한 읽기 전용 트랜잭션에서 같은 스냅숏(REPEATABLE_READ)으로 읽는다. 조회는 DB 에서 합산한다.
 * {@code order_payment.approved_at} 에는 인덱스가 없어 결제 반영 기록을 훑는다 — 31일 상한은 스캔 행 수를 줄이지 못한다. 실행계획 · 지연을 본 뒤 인덱스를 검토한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderSalesSummaryProcessor {

    /** 집계 정의 버전 — 코호트 · 금액 정의가 바뀌면 올린다. 소비자(operations)가 저장한 일별 요약과 함께 남긴다. */
    static final String DEFINITION_VERSION = "v1";
    /** 최대 조회 기간 — 정확히 31일은 허용한다. */
    static final Duration MAX_PERIOD = Duration.ofDays(31);
    /** 통화별 상품 행 상한 — 넘으면 이만큼만 싣고 {@code productsTruncated = true} 다. 카테고리 합산에 전 상품이 필요해 상위 N 이 아니라 안전 상한이다. */
    static final int PRODUCT_LIMIT = 1000;

    private final OrderSalesSummaryQueryPort queryPort;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public OrderSalesSummaryInfo summarize(OrderSalesSummaryCommand command) {
        requireValidPeriod(command);
        var from = command.from();
        var to = command.to();

        List<OrderSalesGroupQueryResult> groupRows = queryPort.findPaidOrderGroups(from, to);
        Map<GroupKey, Money> refunds = refundsByGroup(queryPort.findRecordedRefunds(from, to));
        Map<GroupKey, Map<Claim.Type, Long>> claimCounts = claimCountsByGroup(queryPort.findClaimOrderCounts(from, to));
        List<OrderSalesSummaryInfo.Group> groups = toGroups(groupRows, refunds, claimCounts);

        // 통화마다 따로 읽고(원 · 센트 금액을 한 정렬에 섞지 않는다) 상한보다 한 행 더 읽어 잘렸는지 안다. 통화 코드순으로 잇는다.
        boolean truncated = false;
        List<OrderSalesSummaryInfo.Product> products = new ArrayList<>();
        for (CurrencyCode currency : CurrencyCode.values()) {
            List<OrderSalesProductQueryResult> productRows = queryPort.findProducts(from, to, currency, PRODUCT_LIMIT + 1);
            truncated |= productRows.size() > PRODUCT_LIMIT;
            productRows.stream().limit(PRODUCT_LIMIT)
                .map(row -> new OrderSalesSummaryInfo.Product(row.productId(), row.productName(), row.quantity(), row.lineAmount(), row.orderCount()))
                .forEach(products::add);
        }
        return new OrderSalesSummaryInfo(from, to, DEFINITION_VERSION, groups, List.copyOf(products), truncated);
    }

    private static void requireValidPeriod(OrderSalesSummaryCommand command) {
        if (command.from() == null || command.to() == null || !command.from().isBefore(command.to())
            || Duration.between(command.from(), command.to()).compareTo(MAX_PERIOD) > 0) {
            throw new OrderException(OrderErrorCode.SALES_SUMMARY_PERIOD_INVALID);
        }
    }

    /**
     * 환불 통화가 주문 통화와 다르면(또는 없으면) 섞지도 빼지도 않고 집계 전체를 실패시킨다(500 {@code ORDER_060}) — 환불액은 결제 통화로만 기록되므로
     * 도메인상 불가능한 기록이고, 조용히 빼면 순매출이 틀린 채 일별 요약에 쌓인다.
     */
    private static Map<GroupKey, Money> refundsByGroup(List<OrderSalesRefundQueryResult> rows) {
        Map<GroupKey, Money> refunds = new HashMap<>();
        for (OrderSalesRefundQueryResult row : rows) {
            if (row.refundCurrency() != row.orderCurrency()) {
                log.warn("order sales summary refund currency mismatch. code={}, orderCurrency={}, refundCurrency={}",
                    OrderErrorCode.SALES_SUMMARY_INCONSISTENT.getCode(), row.orderCurrency(), row.refundCurrency());
                throw new OrderException(OrderErrorCode.SALES_SUMMARY_INCONSISTENT);
            }
            refunds.merge(new GroupKey(row.orderCurrency(), row.shippingScope()), Money.of(row.refundedAmount(), row.orderCurrency()), Money::plus);
        }
        return refunds;
    }

    private static Map<GroupKey, Map<Claim.Type, Long>> claimCountsByGroup(List<OrderSalesClaimCountQueryResult> rows) {
        Map<GroupKey, Map<Claim.Type, Long>> counts = new HashMap<>();
        for (OrderSalesClaimCountQueryResult row : rows) {
            counts.computeIfAbsent(new GroupKey(row.currency(), row.shippingScope()), key -> new HashMap<>()).merge(row.type(), row.orderCount(), Math::addExact);
        }
        return counts;
    }

    private static List<OrderSalesSummaryInfo.Group> toGroups(
        List<OrderSalesGroupQueryResult> rows, Map<GroupKey, Money> refunds, Map<GroupKey, Map<Claim.Type, Long>> claimCounts
    ) {
        Set<GroupKey> seen = new HashSet<>();
        List<OrderSalesSummaryInfo.Group> groups = new ArrayList<>(rows.size());
        for (OrderSalesGroupQueryResult row : rows) {
            GroupKey key = new GroupKey(row.currency(), row.shippingScope());
            seen.add(key);
            Money refunded = refunds.getOrDefault(key, Money.zero(row.currency()));
            if (refunded.isGreaterThan(row.grossAmount())) {
                log.warn("order sales summary refund exceeds gross. code={}, currency={}, shippingScope={}",
                    OrderErrorCode.SALES_SUMMARY_INCONSISTENT.getCode(), row.currency(), row.shippingScope());
                throw new OrderException(OrderErrorCode.SALES_SUMMARY_INCONSISTENT);
            }
            Map<Claim.Type, Long> counts = claimCounts.getOrDefault(key, Map.of());
            groups.add(new OrderSalesSummaryInfo.Group(row.shippingScope(), row.paidOrderCount(), row.itemsAmount(), row.shippingFeeAmount(),
                row.grossAmount(), refunded, row.grossAmount().minus(refunded), counts.getOrDefault(Claim.Type.CANCELLATION, 0L),
                counts.getOrDefault(Claim.Type.RETURN, 0L)));
        }
        // 클레임 질의도 코호트 주문에만 걸리므로 결제 그룹에 없는 묶음이 나오면 같은 스냅숏의 기록이 맞지 않는다
        if (!seen.containsAll(refunds.keySet()) || !seen.containsAll(claimCounts.keySet())) {
            log.warn("order sales summary claim group without paid group. code={}", OrderErrorCode.SALES_SUMMARY_INCONSISTENT.getCode());
            throw new OrderException(OrderErrorCode.SALES_SUMMARY_INCONSISTENT);
        }
        return groups;
    }

    private record GroupKey(CurrencyCode currency, ShippingScope shippingScope) {
    }
}
