package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QClaimEntity.claimEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderEntity.orderEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderPaymentEntity.orderPaymentEntity;

import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import com.commercefoundry.domainlayer.order.application.port.out.OrderOverdueFulfillmentQueryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class OrderOverdueFulfillmentQueryAdapter implements OrderOverdueFulfillmentQueryPort {

    private final JPAQueryFactory queryFactory;

    @Override
    public List<CandidateQueryResult> findCandidates(OrderOverdueFulfillmentQuery query, int fetchLimit) {
        return queryFactory.select(Projections.constructor(CandidateQueryResult.class, orderEntity.id, orderPaymentEntity.approvedAt))
            .from(orderEntity)
            .join(orderPaymentEntity).on(approvalForOrder())
            .where(awaitingShipment(), orderPaymentEntity.approvedAt.goe(query.fromInclusive()),
                orderPaymentEntity.approvedAt.lt(query.cutoffExclusive()))
            .orderBy(orderPaymentEntity.approvedAt.asc(), orderEntity.id.asc())
            .limit(fetchLimit)
            .fetch();
    }

    @Override
    public boolean existsWithoutApprovalEvidence() {
        var hasApproval = JPAExpressions.selectOne().from(orderPaymentEntity).where(approvalForOrder());
        return queryFactory.selectOne().from(orderEntity).where(awaitingShipment(), hasApproval.notExists()).fetchFirst() != null;
    }

    private static BooleanExpression approvalForOrder() {
        return orderPaymentEntity.paidOrderId.eq(orderEntity.id)
            .and(orderPaymentEntity.orderId.eq(orderEntity.id))
            .and(orderPaymentEntity.result.eq(OrderPayment.Result.PAID))
            .and(orderPaymentEntity.approvedAt.isNotNull());
    }

    private static BooleanExpression awaitingShipment() {
        // 출고 명령과 같은 보류 조건(Claim.holdsFulfillment)을 DB에서 먼저 거른다.
        var holdingCancellation = JPAExpressions.selectOne().from(claimEntity)
            .where(claimEntity.orderId.eq(orderEntity.id), claimEntity.type.eq(Claim.Type.CANCELLATION),
                claimEntity.status.in(Claim.openCancellationStatuses())
                    .or(claimEntity.status.eq(Claim.Status.RESTORATION_FAILED).and(claimEntity.failureCode.eq(Claim.ORDER_STATUS_UNEXPECTED))));
        return orderEntity.status.eq(OrderStatus.PREPARING)
            .and(orderEntity.shippedAt.isNull())
            .and(orderEntity.deliveredAt.isNull())
            .and(holdingCancellation.notExists());
    }
}
