package com.commercefoundry.domainlayer.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.PaymentApprovalOutcomeAdapter;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.PaymentEntity;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAbortReason;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes.CurrencyOutcome;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentGateway;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import com.commercefoundry.shared.commerce.CurrencyCode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결제 승인 결과 집계 계약 (#224) — H2 와 PostgreSQL 이 같은 결과를 내는지 본다.
 * 범위는 승인 요청 시작 시각 [from, cutoff), 건수는 통화별 서로 다른 주문 수, 통화가 몇 개든 한 문장이다.
 */
@Transactional
abstract class PaymentApprovalOutcomeQueryContract {
    static final Instant FROM = Instant.parse("2026-11-01T00:00:00.000001Z");
    static final Instant CUTOFF = Instant.parse("2026-11-02T00:00:00.000001Z");
    static final Instant MIDDLE = FROM.plusSeconds(3_600);
    static final Instant LAST_INSIDE = CUTOFF.minusNanos(1_000);
    @Autowired PaymentApprovalOutcomeAdapter adapter;
    @Autowired EntityManager entityManager;
    @Autowired EntityManagerFactory entityManagerFactory;

    @Test
    void windowIncludesStartAndExcludesCutoffForBothCounts() {
        failed(1, 101, CurrencyCode.KRW, FROM);
        failed(2, 102, CurrencyCode.KRW, LAST_INSIDE);
        failed(3, 103, CurrencyCode.KRW, FROM.minusNanos(1_000));
        failed(4, 104, CurrencyCode.KRW, CUTOFF);
        approved(5, 105, CurrencyCode.KRW, PaymentStatus.DONE, FROM);
        approved(6, 106, CurrencyCode.KRW, PaymentStatus.DONE, LAST_INSIDE);
        approved(7, 107, CurrencyCode.KRW, PaymentStatus.DONE, FROM.minusNanos(1_000));
        approved(8, 108, CurrencyCode.KRW, PaymentStatus.DONE, CUTOFF);
        flushAndClear();

        assertThat(adapter.countOutcomesByCurrency(FROM, CUTOFF)).containsExactly(new CurrencyOutcome(CurrencyCode.KRW, 2, 2, LAST_INSIDE));
    }

    @Test
    void onlyRowsOutsideTheWindowReturnNoCurrency() {
        failed(1, 101, CurrencyCode.KRW, FROM.minusNanos(1_000));
        approved(2, 102, CurrencyCode.USD, PaymentStatus.DONE, CUTOFF);
        flushAndClear();

        assertThat(adapter.countOutcomesByCurrency(FROM, CUTOFF)).isEmpty();
    }

    @Test
    void repeatedFailuresOfOneOrderCountOnceAndKeepTheLatestAttempt() {
        failed(1, 101, CurrencyCode.KRW, MIDDLE);
        failed(2, 101, CurrencyCode.KRW, MIDDLE.plusSeconds(20));
        failed(3, 101, CurrencyCode.KRW, MIDDLE.plusSeconds(10));
        flushAndClear();

        assertThat(adapter.countOutcomesByCurrency(FROM, CUTOFF))
            .containsExactly(new CurrencyOutcome(CurrencyCode.KRW, 1, 0, MIDDLE.plusSeconds(20)));
    }

    @Test
    void orderApprovedAfterFailureCountsOnBothSidesAndLaterApprovalDoesNotMoveTheFailureTime() {
        failed(1, 101, CurrencyCode.KRW, MIDDLE);
        approved(2, 101, CurrencyCode.KRW, PaymentStatus.DONE, MIDDLE.plusSeconds(60));
        flushAndClear();

        assertThat(adapter.countOutcomesByCurrency(FROM, CUTOFF)).containsExactly(new CurrencyOutcome(CurrencyCode.KRW, 1, 1, MIDDLE));
    }

    @Test
    void currenciesAreSeparatedAndOrderedByCodeInOneSelectWithoutWrites() {
        failed(1, 101, CurrencyCode.USD, MIDDLE.plusSeconds(5));
        failed(2, 102, CurrencyCode.USD, MIDDLE);
        approved(3, 103, CurrencyCode.KRW, PaymentStatus.DONE, MIDDLE);
        approved(4, 104, CurrencyCode.KRW, PaymentStatus.PARTIAL_CANCELED, MIDDLE);
        approved(5, 105, CurrencyCode.KRW, PaymentStatus.CANCELED, MIDDLE);
        flushAndClear();
        var statistics = statistics();

        var outcomes = adapter.countOutcomesByCurrency(FROM, CUTOFF);
        entityManager.flush();

        assertThat(outcomes).containsExactly(
            new CurrencyOutcome(CurrencyCode.KRW, 0, 3, null),
            new CurrencyOutcome(CurrencyCode.USD, 2, 0, MIDDLE.plusSeconds(5)));
        // flush 까지 했는데 준비한 문장이 집계 하나뿐이다 — 쓰기도, 통화별 추가 질의도 없다.
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        assertThat(statistics.getEntityLoadCount()).isZero();
    }

    @Test
    void undecidedAbortedAndLateApprovedAttemptsCountOnNeitherSide() {
        persist(base(1, 101, CurrencyCode.KRW, PaymentStatus.READY, MIDDLE).activeOrderId(101L));
        persist(base(2, 102, CurrencyCode.KRW, PaymentStatus.IN_PROGRESS, MIDDLE).activeOrderId(102L));
        persist(base(3, 103, CurrencyCode.KRW, PaymentStatus.UNKNOWN, MIDDLE).activeOrderId(103L).unknownReason(PaymentUnknownReason.TIMEOUT));
        persist(base(4, 104, CurrencyCode.KRW, PaymentStatus.ABORTED, MIDDLE).abortReason(PaymentAbortReason.ADMIN));
        // 늦은 승인과 그것을 취소한 시도 — 실패에서 온 것과 중단에서 온 것 모두 뺀다.
        persist(withApproval(base(5, 105, CurrencyCode.KRW, PaymentStatus.LATE_APPROVED, MIDDLE)).failureCode("sentinel-failure"));
        persist(withApproval(base(6, 106, CurrencyCode.KRW, PaymentStatus.LATE_APPROVED, MIDDLE)).abortReason(PaymentAbortReason.ADMIN));
        persist(withApproval(base(7, 107, CurrencyCode.KRW, PaymentStatus.CANCELED, MIDDLE)).failureCode("sentinel-failure"));
        persist(withApproval(base(8, 108, CurrencyCode.KRW, PaymentStatus.CANCELED, MIDDLE)).abortReason(PaymentAbortReason.ADMIN));
        flushAndClear();
        assertThat(adapter.countOutcomesByCurrency(FROM, CUTOFF)).isEmpty();

        failed(9, 109, CurrencyCode.KRW, MIDDLE.minusSeconds(1));
        flushAndClear();
        assertThat(adapter.countOutcomesByCurrency(FROM, CUTOFF))
            .containsExactly(new CurrencyOutcome(CurrencyCode.KRW, 1, 0, MIDDLE.minusSeconds(1)));
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    private Statistics statistics() {
        var statistics = entityManagerFactory.unwrap(SessionFactoryImplementor.class).getStatistics();
        statistics.clear();
        return statistics;
    }

    private void failed(long id, long orderId, CurrencyCode currency, Instant approvalStartedAt) {
        // 재조회로 확정된 실패처럼 미확정 사유 이력이 남아 있어도 실패로 센다.
        persist(base(id, orderId, currency, PaymentStatus.FAILED, approvalStartedAt).failureCode("sentinel-failure")
            .unknownReason(PaymentUnknownReason.TIMEOUT));
    }

    private void approved(long id, long orderId, CurrencyCode currency, PaymentStatus status, Instant approvalStartedAt) {
        persist(withApproval(base(id, orderId, currency, status, approvalStartedAt)).activeOrderId(orderId));
    }

    private void persist(PaymentEntity.PaymentEntityBuilder builder) {
        entityManager.persist(builder.build());
    }

    private static PaymentEntity.PaymentEntityBuilder withApproval(PaymentEntity.PaymentEntityBuilder builder) {
        // 승인 시각은 창 밖이다 — 범위 기준이 승인 시각이 아니라 승인 요청 시작 시각임을 함께 본다.
        return builder.method(PaymentMethod.CARD).approvedAt(CUTOFF.plusSeconds(60));
    }

    private static PaymentEntity.PaymentEntityBuilder base(
        long id, long orderId, CurrencyCode currency, PaymentStatus status, Instant approvalStartedAt
    ) {
        // 공개 저장소 — 결제키 · 주문번호는 실값이 아닌 sentinel 이다.
        return PaymentEntity.builder().id(id).orderId(orderId).memberId(1L).pgOrderId("sentinel-" + id).gateway(PaymentGateway.TOSS)
            .totalAmount(1000).totalCurrency(currency).orderName("sentinel-order").status(status).orderSynced(false)
            .paymentKey("sentinel-key-" + id).approvalStartedAt(approvalStartedAt);
    }
}
