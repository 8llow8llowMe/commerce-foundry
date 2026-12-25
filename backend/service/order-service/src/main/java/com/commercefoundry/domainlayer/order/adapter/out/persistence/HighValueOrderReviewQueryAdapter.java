package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderEntity.orderEntity;

import com.commercefoundry.domainlayer.order.application.command.HighValueOrderReviewQuery;
import com.commercefoundry.domainlayer.order.application.port.out.HighValueOrderReviewQueryPort;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 고액 주문 검토 후보 (#224) — 결제가 끝났고 아직 출고 전인 주문을 결제 금액(배송비 포함)과 그 주문 통화의 하한으로 고른다. 통화가 다른 금액끼리 비교하지 않는다.
 * 상태 · 생성 시각 범위는 {@code idx_orders_status_created_at_id} 가 좁힐 수 있고 금액은 그 안에서 거른다.
 */
@Repository
@RequiredArgsConstructor
public class HighValueOrderReviewQueryAdapter implements HighValueOrderReviewQueryPort {

    private final JPAQueryFactory queryFactory;

    @Override
    public List<CandidateQueryResult> findCandidates(HighValueOrderReviewQuery query, int fetchLimit) {
        return queryFactory.select(Projections.constructor(CandidateQueryResult.class, orderEntity.id, orderEntity.createdAt))
            .from(orderEntity)
            .where(orderEntity.status.in(OrderStatus.PAID, OrderStatus.MAKING, OrderStatus.PREPARING),
                orderEntity.createdAt.goe(query.fromInclusive()), orderEntity.createdAt.lt(query.cutoffExclusive()),
                atLeast(CurrencyCode.KRW, query.minKrwAmount()).or(atLeast(CurrencyCode.USD, query.minUsdAmount())),
                orderEntity.id.gt(query.afterOrderId()))
            .orderBy(orderEntity.id.asc())
            .limit(fetchLimit)
            .fetch();
    }

    private static BooleanExpression atLeast(CurrencyCode currency, long minAmount) {
        return orderEntity.totalCurrency.eq(currency).and(orderEntity.totalAmount.goe(minAmount));
    }
}
