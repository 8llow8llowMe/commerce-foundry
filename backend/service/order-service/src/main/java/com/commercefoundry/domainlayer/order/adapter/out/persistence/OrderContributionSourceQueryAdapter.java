package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QClaimEntity.claimEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QClaimItemEntity.claimItemEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderEntity.orderEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderItemEntity.orderItemEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderPaymentEntity.orderPaymentEntity;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class OrderContributionSourceQueryAdapter implements OrderContributionSourceQueryPort {

    private final JPAQueryFactory queryFactory;

    @Override
    public List<Approval> findApprovals(OrderContributionSourceQuery query, int limit) {
        BooleanExpression cursor = query.afterApprovedAt() == null ? null
            : orderPaymentEntity.approvedAt.gt(query.afterApprovedAt())
                .or(orderPaymentEntity.approvedAt.eq(query.afterApprovedAt()).and(orderPaymentEntity.id.gt(query.afterApprovalId())));
        BooleanExpression currency = query.currency() == null ? null : orderPaymentEntity.totalCurrency.eq(query.currency());
        // 먼저 PAID 코호트를 고정한다. 주문을 먼저 JOIN 하면 논리 FK가 깨진 행이 조용히 사라진다.
        return queryFactory.select(Projections.constructor(Approval.class, orderPaymentEntity.id, orderPaymentEntity.orderId,
                orderPaymentEntity.paidOrderId, orderPaymentEntity.paymentId, orderPaymentEntity.approvedAt, orderPaymentEntity.totalAmount,
                orderPaymentEntity.totalCurrency))
            .from(orderPaymentEntity)
            .where(orderPaymentEntity.result.eq(OrderPayment.Result.PAID), orderPaymentEntity.approvedAt.goe(query.from()),
                orderPaymentEntity.approvedAt.lt(query.to()), currency, cursor)
            .orderBy(orderPaymentEntity.approvedAt.asc(), orderPaymentEntity.id.asc())
            .limit(limit)
            .fetch();
    }

    @Override
    public List<DecisionRow> findDecisions(List<Long> paymentIds) {
        // 승인 시각이 없는 거절도 조회한다. 기간 필터를 적용하면 원천 부재와 구분할 수 없다.
        return queryFactory.select(Projections.constructor(DecisionRow.class, orderPaymentEntity.id, orderPaymentEntity.orderId,
                orderPaymentEntity.paymentId, orderPaymentEntity.approvedAt, orderPaymentEntity.totalCurrency, orderPaymentEntity.result,
                orderPaymentEntity.restorationClaimId, orderPaymentEntity.restoredAt))
            .from(orderPaymentEntity)
            .where(orderPaymentEntity.paymentId.in(paymentIds))
            .fetch();
    }

    @Override
    public List<OrderAmounts> findOrders(List<Long> orderIds) {
        return queryFactory.select(Projections.constructor(OrderAmounts.class, orderEntity.id, orderEntity.itemsAmount, orderEntity.itemsCurrency,
                orderEntity.shippingFeeAmount, orderEntity.shippingFeeCurrency, orderEntity.totalAmount, orderEntity.totalCurrency))
            .from(orderEntity)
            .where(orderEntity.id.in(orderIds))
            .fetch();
    }

    @Override
    public List<Line> findLines(List<Long> orderIds) {
        return queryFactory.select(Projections.constructor(Line.class, orderItemEntity.orderId, orderItemEntity.id, orderItemEntity.productId,
                orderItemEntity.skuId, orderItemEntity.quantity, orderItemEntity.unitPriceAmount, orderItemEntity.unitPriceCurrency,
                orderItemEntity.lineAmount, orderItemEntity.lineCurrency))
            .from(orderItemEntity)
            .where(orderItemEntity.orderId.in(orderIds))
            .orderBy(orderItemEntity.orderId.asc(), orderItemEntity.lineNo.asc(), orderItemEntity.id.asc())
            .fetch();
    }

    @Override
    public List<Refund> findRecordedRefunds(List<Long> orderIds) {
        return queryFactory.select(Projections.constructor(Refund.class, claimEntity.orderId, claimEntity.id, claimEntity.paymentId,
                claimEntity.type, claimEntity.expectedRefundAmount, claimEntity.expectedRefundCurrency, claimEntity.deductionAmount, claimEntity.restock))
            .from(claimEntity)
            .where(claimEntity.orderId.in(orderIds), claimEntity.status.in(Claim.refundRecordedStatuses()))
            .orderBy(claimEntity.orderId.asc(), claimEntity.id.asc())
            .fetch();
    }

    @Override
    public List<RefundLine> findRecordedRefundLines(List<Long> orderIds) {
        return queryFactory.select(Projections.constructor(RefundLine.class, claimItemEntity.claimId, claimItemEntity.orderItemId,
                claimItemEntity.quantity))
            .from(claimItemEntity)
            .join(claimEntity).on(claimEntity.id.eq(claimItemEntity.claimId))
            .where(claimEntity.orderId.in(orderIds), claimEntity.status.in(Claim.refundRecordedStatuses()))
            .orderBy(claimItemEntity.claimId.asc(), claimItemEntity.orderItemId.asc())
            .fetch();
    }
}
