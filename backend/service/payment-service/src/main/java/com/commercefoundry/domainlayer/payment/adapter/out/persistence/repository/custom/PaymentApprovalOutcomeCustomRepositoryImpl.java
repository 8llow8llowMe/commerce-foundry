package com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.QPaymentEntity.paymentEntity;

import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.DateTimeExpression;
import com.querydsl.core.types.dsl.NumberExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 결제 승인 결과의 읽기 전용 집계 (#224). 통화가 몇 개든 한 문장이다. 상태 목록과 승인 요청 시작 시각 범위로 걸러
 * 인덱스 {@code idx_payment_status_approval_started_at_id} 를 쓸 수 있게 한다.
 */
@Repository
@RequiredArgsConstructor
public class PaymentApprovalOutcomeCustomRepositoryImpl implements PaymentApprovalOutcomeCustomRepository {

    private final JPAQueryFactory queryFactory;

    @Override
    public List<PaymentApprovalOutcomes.CurrencyOutcome> countOutcomesByCurrency(Instant fromInclusive, Instant cutoffExclusive) {
        BooleanExpression failed = paymentEntity.status.eq(PaymentStatus.FAILED);
        // 거절 코드 · 중단 사유가 남은 CANCELED 는 늦은 승인을 취소한 시도다 — 주문을 결제 완료로 만든 승인이 아니라서 뺀다.
        BooleanExpression normallyApproved = paymentEntity.status.in(PaymentStatus.DONE, PaymentStatus.PARTIAL_CANCELED, PaymentStatus.CANCELED)
            .and(paymentEntity.failureCode.isNull()).and(paymentEntity.abortReason.isNull());
        // count(distinct ...) 와 max 는 null 을 세지 않는다.
        NumberExpression<Long> failedOrders = orderIdWhen(failed).countDistinct();
        NumberExpression<Long> approvedOrders = orderIdWhen(normallyApproved).countDistinct();
        DateTimeExpression<Instant> lastFailedAttemptAt =
            new CaseBuilder().when(failed).then(paymentEntity.approvalStartedAt).otherwise((Instant) null).max();

        return queryFactory.select(paymentEntity.totalCurrency, failedOrders, approvedOrders, lastFailedAttemptAt)
            .from(paymentEntity)
            .where(paymentEntity.status.in(PaymentStatus.FAILED, PaymentStatus.DONE, PaymentStatus.PARTIAL_CANCELED, PaymentStatus.CANCELED),
                paymentEntity.approvalStartedAt.goe(fromInclusive), paymentEntity.approvalStartedAt.lt(cutoffExclusive),
                failed.or(normallyApproved))
            .groupBy(paymentEntity.totalCurrency)
            .orderBy(paymentEntity.totalCurrency.asc())
            .setHint("jakarta.persistence.query.timeout", 2000)
            .fetch().stream()
            .map(row -> new PaymentApprovalOutcomes.CurrencyOutcome(
                row.get(paymentEntity.totalCurrency), row.get(failedOrders), row.get(approvedOrders), row.get(lastFailedAttemptAt)))
            .toList();
    }

    private static NumberExpression<Long> orderIdWhen(BooleanExpression condition) {
        return new CaseBuilder().when(condition).then(paymentEntity.orderId).otherwise((Long) null);
    }
}
