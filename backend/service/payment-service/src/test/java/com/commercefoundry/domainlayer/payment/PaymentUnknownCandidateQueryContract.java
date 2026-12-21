package com.commercefoundry.domainlayer.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.PaymentUnknownCandidateAdapter;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.PaymentEntity;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentUnknownCandidateProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAbortReason;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentGateway;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates.Candidate;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates.Cursor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import com.commercefoundry.shared.commerce.CurrencyCode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결과 미확정 결제 후보 질의 계약 (#224) — H2 와 PostgreSQL 이 같은 결과를 내는지 본다.
 * 범위는 승인 요청 시작 시각 [from, cutoff), 정렬은 (시각, 아이디) 오름차순, 사유 전부(MANUAL_REVIEW 포함), UNKNOWN 이 아닌 상태는 사유 이력이 남아도 제외한다.
 */
@Transactional
abstract class PaymentUnknownCandidateQueryContract {
    static final Instant FROM = Instant.parse("2026-11-01T00:00:00.000001Z");
    static final Instant CUTOFF = Instant.parse("2026-11-02T00:00:00.000001Z");
    static final Instant MIDDLE = FROM.plusSeconds(3_600);
    @Autowired PaymentUnknownCandidateAdapter adapter;
    @Autowired EntityManager entityManager;
    @Autowired EntityManagerFactory entityManagerFactory;

    @Test
    void emptyRangeReturnsNoCandidates() {
        unknown(10, FROM.minusSeconds(1), PaymentUnknownReason.TIMEOUT);
        unknown(11, CUTOFF, PaymentUnknownReason.TIMEOUT);
        flushAndClear();
        assertThat(adapter.findUnknownCandidates(FROM, CUTOFF, 10, null)).isEmpty();
    }

    @Test
    void boundariesOrderingAllReasonsAndExclusionsInOneSelect() {
        // 같은 시각은 아이디 오름차순이어야 한다 — 삽입 순서를 아이디와 반대로 둔다.
        List<Candidate> expected = new ArrayList<>();
        expected.add(new Candidate(500, FROM, PaymentUnknownReason.SERVER_ERROR));
        var reasons = PaymentUnknownReason.values();
        for (int index = reasons.length - 1; index >= 0; index--) {
            unknown(200 + index, MIDDLE, reasons[index]);
        }
        for (int index = 0; index < reasons.length; index++) {
            expected.add(new Candidate(200 + index, MIDDLE, reasons[index]));
        }
        expected.add(new Candidate(100, CUTOFF.minusNanos(1_000), PaymentUnknownReason.MANUAL_REVIEW));
        unknown(100, CUTOFF.minusNanos(1_000), PaymentUnknownReason.MANUAL_REVIEW);
        unknown(500, FROM, PaymentUnknownReason.SERVER_ERROR);
        unknown(501, FROM.minusNanos(1_000), PaymentUnknownReason.MANUAL_REVIEW);
        unknown(502, CUTOFF, PaymentUnknownReason.MANUAL_REVIEW);
        // 범위 안이지만 UNKNOWN 이 아니다 — 재조회로 확정된 DONE · FAILED 는 사유 이력이 남아 있어도 빠진다.
        other(300, PaymentStatus.IN_PROGRESS, null);
        other(301, PaymentStatus.READY, null);
        other(302, PaymentStatus.DONE, PaymentUnknownReason.MANUAL_REVIEW);
        other(303, PaymentStatus.FAILED, PaymentUnknownReason.TIMEOUT);
        other(304, PaymentStatus.ABORTED, null);
        other(305, PaymentStatus.LATE_APPROVED, PaymentUnknownReason.SERVER_ERROR);
        flushAndClear();

        var statistics = statistics();
        var candidates = adapter.findUnknownCandidates(FROM, CUTOFF, 50, null);

        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        assertThat(candidates).containsExactlyElementsOf(expected);
    }

    @Test
    void limitKeepsOrderAndProcessorTruncatesWithOneExtraRow() {
        unknown(3, MIDDLE.plusSeconds(2), PaymentUnknownReason.TIMEOUT);
        unknown(1, MIDDLE, PaymentUnknownReason.CONTRACT);
        unknown(2, MIDDLE.plusSeconds(1), PaymentUnknownReason.MANUAL_REVIEW);
        flushAndClear();

        assertThat(adapter.findUnknownCandidates(FROM, CUTOFF, 2, null)).extracting(Candidate::paymentId).containsExactly(1L, 2L);

        var processor = new PaymentUnknownCandidateProcessor(adapter);
        var statistics = statistics();
        var truncated = processor.findUnknownCandidates(FROM, CUTOFF, 2, null);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        assertThat(truncated.truncated()).isTrue();
        assertThat(truncated.candidates()).extracting(Candidate::paymentId).containsExactly(1L, 2L);

        var exact = processor.findUnknownCandidates(FROM, CUTOFF, 3, null);
        assertThat(exact.truncated()).isFalse();
        assertThat(exact.candidates()).extracting(Candidate::paymentId).containsExactly(1L, 2L, 3L);
    }

    @Test
    void aTieAtTheLimitBoundaryKeepsIdOrderAndTruncates() {
        // 같은 시각 3건에 limit 2 — 시각이 같아도 아이디 오름차순으로 자르고 잘림을 알린다.
        unknown(7, MIDDLE, PaymentUnknownReason.TIMEOUT);
        unknown(5, MIDDLE, PaymentUnknownReason.CONTRACT);
        unknown(6, MIDDLE, PaymentUnknownReason.MANUAL_REVIEW);
        flushAndClear();

        var page = new PaymentUnknownCandidateProcessor(adapter).findUnknownCandidates(FROM, CUTOFF, 2, null);

        assertThat(page.truncated()).isTrue();
        assertThat(page.candidates()).extracting(Candidate::paymentId).containsExactly(5L, 6L);
    }

    @Test
    void keysetContinuesAFullSameTimestampPageWhileTheLegacyRequestRepeatsIt() {
        for (long paymentId = 152; paymentId >= 101; paymentId--) {
            unknown(paymentId, MIDDLE, PaymentUnknownReason.TIMEOUT);
        }
        unknown(90, MIDDLE.plusNanos(1_000), PaymentUnknownReason.MANUAL_REVIEW);
        unknown(91, CUTOFF, PaymentUnknownReason.TIMEOUT);
        flushAndClear();
        var processor = new PaymentUnknownCandidateProcessor(adapter);

        var first = processor.findUnknownCandidates(FROM, CUTOFF, 50, null);
        assertThat(first.truncated()).isTrue();
        assertThat(first.candidates()).extracting(Candidate::paymentId)
            .containsExactlyElementsOf(LongStream.rangeClosed(101, 150).boxed().toList());
        assertThat(processor.findUnknownCandidates(MIDDLE, CUTOFF, 50, null)).isEqualTo(first);

        var tail = first.candidates().getLast();
        var statistics = statistics();
        var next = processor.findUnknownCandidates(FROM, CUTOFF, 50, new Cursor(tail.approvalStartedAt(), tail.paymentId()));

        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        assertThat(next.truncated()).isFalse();
        assertThat(next.candidates()).extracting(Candidate::paymentId).containsExactly(151L, 152L, 90L);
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

    private void unknown(long id, Instant approvalStartedAt, PaymentUnknownReason reason) {
        entityManager.persist(base(id, PaymentStatus.UNKNOWN).activeOrderId(id).approvalStartedAt(approvalStartedAt).unknownReason(reason).build());
    }

    private void other(long id, PaymentStatus status, PaymentUnknownReason reasonHistory) {
        var builder = base(id, status).approvalStartedAt(MIDDLE).unknownReason(reasonHistory);
        switch (status) {
            case DONE -> builder.activeOrderId(id).method(PaymentMethod.CARD).approvedAt(MIDDLE.plusSeconds(1));
            case FAILED -> builder.failureCode("sentinel-failure");
            case LATE_APPROVED -> builder.failureCode("sentinel-failure").method(PaymentMethod.CARD).approvedAt(MIDDLE.plusSeconds(1));
            case ABORTED -> builder.abortReason(PaymentAbortReason.ADMIN);
            default -> builder.activeOrderId(id);
        }
        entityManager.persist(builder.build());
    }

    private static PaymentEntity.PaymentEntityBuilder base(long id, PaymentStatus status) {
        // 공개 저장소 — 결제키 · 주문번호는 실값이 아닌 sentinel 이다.
        return PaymentEntity.builder().id(id).orderId(id).memberId(1L).pgOrderId("sentinel-" + id).gateway(PaymentGateway.TOSS)
            .totalAmount(1000).totalCurrency(CurrencyCode.KRW).orderName("sentinel-order").status(status).orderSynced(false)
            .paymentKey("sentinel-key-" + id);
    }
}
