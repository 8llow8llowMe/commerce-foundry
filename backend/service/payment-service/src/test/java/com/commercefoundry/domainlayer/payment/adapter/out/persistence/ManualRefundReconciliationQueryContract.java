package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import static com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status.EXTERNAL_PG_REFUNDED;
import static com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status.OFF_PG_REFUNDED;
import static com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status.PENDING;
import static com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status.REJECTED;
import static com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status.SUCCEEDED;
import static com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status.VOIDED;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.PaymentAutoCancelEntity;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.PaymentCancelEntity;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.PaymentAutoCancelRepository;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.PaymentCancelRepository;
import com.commercefoundry.domainlayer.payment.application.info.ManualRefundReconciliationInfo;
import com.commercefoundry.domainlayer.payment.application.service.processor.ManualRefundReconciliationProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAutoCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
abstract class ManualRefundReconciliationQueryContract {

    private static final long PAYMENT_ID = 101;
    private static final Money AMOUNT = Money.of(500, CurrencyCode.KRW);

    @Autowired PaymentCancelRepository cancellations;
    @Autowired PaymentAutoCancelRepository autoCancellations;
    @Autowired ManualRefundReconciliationProcessor processor;

    @BeforeEach
    void clearLedger() {
        autoCancellations.deleteAllInBatch();
        cancellations.deleteAllInBatch();
    }

    @Test
    void emptyAndNonRefundedLedgersHaveNoCandidates() {
        assertEmpty(processor.candidates(0, null, 100));

        row(1, PENDING);
        row(2, REJECTED);
        row(3, SUCCEEDED);
        row(4, VOIDED);

        assertEmpty(processor.candidates(0, null, 100));
    }

    @Test
    void fixedUpperBoundAndExclusiveCursorKeepPagesOrderedAndExcludeAutoCancellationClaim() {
        row(30, OFF_PG_REFUNDED);
        row(10, EXTERNAL_PG_REFUNDED);
        row(20, PENDING);
        row(99, OFF_PG_REFUNDED);
        saveAutoCancellation(99);

        var first = processor.candidates(0, null, 1);
        assertThat(first.upperClaimId()).isEqualTo(30);
        assertThat(first.items()).containsExactly(new ManualRefundReconciliationInfo.Candidate(10, PAYMENT_ID, EXTERNAL_PG_REFUNDED));
        assertThat(first.nextAfterClaimId()).isEqualTo(10);

        row(40, EXTERNAL_PG_REFUNDED);
        var last = processor.candidates(first.nextAfterClaimId(), first.upperClaimId(), 1);
        assertThat(last.upperClaimId()).isEqualTo(30);
        assertThat(last.items()).containsExactly(new ManualRefundReconciliationInfo.Candidate(30, PAYMENT_ID, OFF_PG_REFUNDED));
        assertThat(last.nextAfterClaimId()).isNull();

        var fresh = processor.candidates(0, null, 100);
        assertThat(fresh.upperClaimId()).isEqualTo(40);
        assertThat(fresh.items()).extracting(ManualRefundReconciliationInfo.Candidate::claimId).containsExactly(10L, 30L, 40L);
        assertThat(fresh.nextAfterClaimId()).isNull();
    }

    @Test
    void newSweepFindsOlderClaimThatChangedAfterItsCursorWasPassed() {
        row(5, REJECTED);
        row(10, EXTERNAL_PG_REFUNDED);
        row(20, OFF_PG_REFUNDED);
        var first = processor.candidates(0, null, 1);
        assertThat(first.nextAfterClaimId()).isEqualTo(10);

        var old = cancellations.findById(5L).orElseThrow();
        old.setStatus(old.toDomain().externallyRefunded(OFF_PG_REFUNDED).status());
        cancellations.saveAndFlush(old);

        assertThat(processor.candidates(first.nextAfterClaimId(), first.upperClaimId(), 100).items())
            .extracting(ManualRefundReconciliationInfo.Candidate::claimId).containsExactly(20L);
        assertThat(processor.candidates(0, null, 100).items())
            .extracting(ManualRefundReconciliationInfo.Candidate::claimId).containsExactly(5L, 10L, 20L);
    }

    private void row(long claimId, PaymentCancel.Status status) {
        cancellations.saveAndFlush(PaymentCancelEntity.from(new PaymentCancel(claimId, PAYMENT_ID, AMOUNT, status)));
    }

    private void saveAutoCancellation(long claimId) {
        var autoCancel = new PaymentAutoCancel(PAYMENT_ID, claimId, "synthetic-test-intent", AMOUNT, PaymentAutoCancel.State.MANUAL_REVIEW,
            1, Instant.parse("2026-11-01T00:00:00Z"), null, null, Instant.parse("2026-11-01T00:00:00Z"), null, "test");
        autoCancellations.saveAndFlush(PaymentAutoCancelEntity.from(autoCancel));
    }

    private static void assertEmpty(ManualRefundReconciliationInfo result) {
        assertThat(result.upperClaimId()).isZero();
        assertThat(result.items()).isEmpty();
        assertThat(result.nextAfterClaimId()).isNull();
    }
}
