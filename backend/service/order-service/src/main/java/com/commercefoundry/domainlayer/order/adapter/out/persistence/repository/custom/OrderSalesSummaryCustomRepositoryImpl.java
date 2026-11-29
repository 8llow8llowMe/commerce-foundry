package com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QClaimEntity.claimEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderEntity.orderEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderItemEntity.orderItemEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderPaymentEntity.orderPaymentEntity;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesClaimCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesGroupQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesProductQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesRefundQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.querydsl.core.Tuple;
import com.querydsl.core.types.Expression;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.core.types.dsl.NumberExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 리포트용 주문 매출 집계 (#220, {@code order-flow-guide.md} §2-6) — 독립 집계 저장소. 기존 쓰기 저장소 · 엔티티는 바꾸지 않는다.
 *
 * <p>코호트는 {@code order_payment.result = PAID} 이고 {@code approved_at ∈ [from, to)} 인 행이다. {@code paid_order_id} 가 주문당 결제 완료 1건 유니크라
 * 주문을 두 번 세지 않는다. 연관관계가 없어 엔티티 조인({@code join(entity).on(...)})으로 묶는다.
 * {@code approved_at} 에는 인덱스가 없어 결제 반영 기록을 훑는다(31일 상한은 스캔 행 수를 줄이지 못한다).
 *
 * <p>SUM(bigint)의 DB별 반환 타입에 기대지 않는다 — DB 에서 decimal 로 합산하고 정확한 long 변환만 허용한다(넘치면 {@link ArithmeticException},
 * 어댑터가 {@code ORDER_060} 으로 바꾼다). payment {@code PaymentApprovalSummaryCustomRepositoryImpl}(#550)과 같은 방식이다.
 */
@Repository
@RequiredArgsConstructor
public class OrderSalesSummaryCustomRepositoryImpl implements OrderSalesSummaryCustomRepository {

    private final JPAQueryFactory queryFactory;

    @Override
    public List<OrderSalesGroupQueryResult> findPaidOrderGroups(Instant from, Instant to) {
        NumberExpression<Long> orderCount = orderEntity.id.count();
        NumberExpression<BigDecimal> itemsAmount = decimalSum(orderEntity.itemsAmount);
        NumberExpression<BigDecimal> shippingFeeAmount = decimalSum(orderEntity.shippingFeeAmount);
        NumberExpression<BigDecimal> grossAmount = decimalSum(orderEntity.totalAmount);
        List<Tuple> rows = queryFactory.select(orderEntity.totalCurrency, orderEntity.shippingScope, orderCount, itemsAmount, shippingFeeAmount, grossAmount)
            .from(orderPaymentEntity)
            .join(orderEntity).on(orderEntity.id.eq(orderPaymentEntity.paidOrderId))
            .where(paidWithin(from, to))
            .groupBy(orderEntity.totalCurrency, orderEntity.shippingScope)
            .orderBy(orderEntity.totalCurrency.asc(), orderEntity.shippingScope.asc())
            .fetch();
        // items · shipping · total 통화가 같다는 것은 orders 의 check 제약(ck_orders_total_amount_consistent)이 보장한다
        return rows.stream().map(row -> {
            CurrencyCode currency = row.get(orderEntity.totalCurrency);
            return new OrderSalesGroupQueryResult(currency, row.get(orderEntity.shippingScope), row.get(orderCount),
                Money.of(exact(row.get(itemsAmount)), currency), Money.of(exact(row.get(shippingFeeAmount)), currency),
                Money.of(exact(row.get(grossAmount)), currency));
        }).toList();
    }

    @Override
    public List<OrderSalesRefundQueryResult> findRecordedRefunds(Instant from, Instant to) {
        NumberExpression<BigDecimal> refundedAmount = decimalSum(claimEntity.expectedRefundAmount);
        // 환불 통화로도 묶어 주문 통화와 다른 행을 합치지 않고 드러낸다 — 판정은 Processor 가 한다
        List<Tuple> rows = queryFactory.select(orderEntity.totalCurrency, orderEntity.shippingScope, claimEntity.expectedRefundCurrency, refundedAmount)
            .from(claimEntity)
            .join(orderPaymentEntity).on(orderPaymentEntity.paidOrderId.eq(claimEntity.orderId))
            .join(orderEntity).on(orderEntity.id.eq(claimEntity.orderId))
            .where(paidWithin(from, to), claimEntity.status.in(Claim.refundRecordedStatuses()))
            .groupBy(orderEntity.totalCurrency, orderEntity.shippingScope, claimEntity.expectedRefundCurrency)
            .fetch();
        return rows.stream().map(row -> new OrderSalesRefundQueryResult(row.get(orderEntity.totalCurrency), row.get(orderEntity.shippingScope),
            row.get(claimEntity.expectedRefundCurrency), exact(row.get(refundedAmount)))).toList();
    }

    @Override
    public List<OrderSalesClaimCountQueryResult> findClaimOrderCounts(Instant from, Instant to) {
        // 한 주문에 같은 유형의 클레임이 여럿이어도 주문 하나로 센다
        NumberExpression<Long> orderCount = claimEntity.orderId.countDistinct();
        List<Tuple> rows = queryFactory.select(orderEntity.totalCurrency, orderEntity.shippingScope, claimEntity.type, orderCount)
            .from(claimEntity)
            .join(orderPaymentEntity).on(orderPaymentEntity.paidOrderId.eq(claimEntity.orderId))
            .join(orderEntity).on(orderEntity.id.eq(claimEntity.orderId))
            .where(paidWithin(from, to), claimEntity.status.ne(Claim.Status.REJECTED))
            .groupBy(orderEntity.totalCurrency, orderEntity.shippingScope, claimEntity.type)
            .fetch();
        return rows.stream().map(row -> new OrderSalesClaimCountQueryResult(row.get(orderEntity.totalCurrency), row.get(orderEntity.shippingScope),
            row.get(claimEntity.type), row.get(orderCount))).toList();
    }

    @Override
    public List<OrderSalesProductQueryResult> findProducts(Instant from, Instant to, CurrencyCode currency, int limit) {
        NumberExpression<BigDecimal> quantity = decimalSum(orderItemEntity.quantity);
        NumberExpression<BigDecimal> lineAmount = decimalSum(orderItemEntity.lineAmount);
        NumberExpression<Long> orderCount = orderItemEntity.orderId.countDistinct();
        NumberExpression<Long> latestItemId = orderItemEntity.id.max();
        List<Tuple> rows = queryFactory.select(orderItemEntity.productId, orderItemEntity.lineCurrency, quantity, lineAmount, orderCount, latestItemId)
            .from(orderPaymentEntity)
            .join(orderItemEntity).on(orderItemEntity.orderId.eq(orderPaymentEntity.paidOrderId))
            // 통화마다 따로 정렬 · 상한을 둔다 — 원 · 센트 금액을 한 정렬에 섞지 않는다
            .where(paidWithin(from, to), orderItemEntity.lineCurrency.eq(currency))
            .groupBy(orderItemEntity.productId, orderItemEntity.lineCurrency)
            .orderBy(lineAmount.desc(), orderItemEntity.productId.asc())
            .limit(limit)
            .fetch();
        if (rows.isEmpty()) {
            return List.of();
        }
        // 상품명은 묶음마다 가장 최근 주문 항목의 스냅숏 — 아이디를 모아 한 번에 읽는다(행마다 읽지 않는다, 최대 limit 개)
        List<Long> latestItemIds = rows.stream().map(row -> row.get(latestItemId)).toList();
        Map<Long, String> names = queryFactory.select(orderItemEntity.id, orderItemEntity.productName)
            .from(orderItemEntity)
            .where(orderItemEntity.id.in(latestItemIds))
            .fetch().stream()
            .collect(Collectors.toMap(row -> row.get(orderItemEntity.id), row -> row.get(orderItemEntity.productName)));
        return rows.stream().map(row -> {
            String productName = names.get(row.get(latestItemId));
            if (productName == null) {
                // 같은 스냅숏에서 방금 센 항목이 없으면 기록이 맞지 않는다
                throw new OrderException(OrderErrorCode.SALES_SUMMARY_INCONSISTENT);
            }
            CurrencyCode lineCurrency = row.get(orderItemEntity.lineCurrency);
            return new OrderSalesProductQueryResult(row.get(orderItemEntity.productId), productName, exact(row.get(quantity)),
                Money.of(exact(row.get(lineAmount)), lineCurrency), row.get(orderCount));
        }).toList();
    }

    private static BooleanExpression paidWithin(Instant from, Instant to) {
        return orderPaymentEntity.result.eq(OrderPayment.Result.PAID)
            .and(orderPaymentEntity.approvedAt.goe(from))
            .and(orderPaymentEntity.approvedAt.lt(to));
    }

    private static NumberExpression<BigDecimal> decimalSum(Expression<? extends Number> value) {
        return Expressions.numberTemplate(BigDecimal.class, "sum(cast({0} as BigDecimal))", value);
    }

    /** decimal 합 → long. 범위를 넘으면 {@link ArithmeticException} 이다. 합칠 행이 없으면(null) 0 이다. */
    private static long exact(BigDecimal value) {
        return value == null ? 0L : value.longValueExact();
    }
}
