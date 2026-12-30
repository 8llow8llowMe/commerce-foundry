package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import static com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.QPaymentEntity.paymentEntity;

import com.commercefoundry.domainlayer.payment.application.command.PaymentApprovedCohortQuery;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentApprovedCohortQueryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PaymentApprovedReferenceQueryResult;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PaymentApprovedCohortQueryAdapter implements PaymentApprovedCohortQueryPort {

    private final JPAQueryFactory queryFactory;

    @Override
    public List<PaymentApprovedReferenceQueryResult> findReferences(PaymentApprovedCohortQuery query, int limit) {
        BooleanExpression cursor = query.afterApprovedAt() == null ? null
            : paymentEntity.approvedAt.gt(query.afterApprovedAt())
                .or(paymentEntity.approvedAt.eq(query.afterApprovedAt()).and(paymentEntity.id.gt(query.afterPaymentId())));
        return queryFactory.select(paymentEntity.id, paymentEntity.orderId, paymentEntity.approvedAt, paymentEntity.totalCurrency)
            .from(paymentEntity)
            .where(paymentEntity.approvedAt.goe(query.from()), paymentEntity.approvedAt.lt(query.to()),
                query.currency() == null ? null : paymentEntity.totalCurrency.eq(query.currency()),
                paymentEntity.status.in(PaymentStatus.DONE, PaymentStatus.PARTIAL_CANCELED, PaymentStatus.CANCELED),
                paymentEntity.failureCode.isNull(), paymentEntity.abortReason.isNull(), cursor)
            .orderBy(paymentEntity.approvedAt.asc(), paymentEntity.id.asc())
            .limit(limit)
            .setHint("jakarta.persistence.query.timeout", 2000)
            .fetch().stream()
            .map(row -> new PaymentApprovedReferenceQueryResult(row.get(paymentEntity.id), row.get(paymentEntity.orderId), row.get(paymentEntity.approvedAt),
                row.get(paymentEntity.totalCurrency)))
            .toList();
    }
}
