package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import static com.commercefoundry.domainlayer.payment.support.PaymentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.PaymentCancelExternalRefundResponse;
import com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter.PaymentInternalPresenter;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.UnreconciledRefundEvidenceEntity;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.custom.PaymentAdminCustomRepositoryImpl;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.info.ManualRefundReconciliationInfo;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Channel;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelVoidInfo;
import com.commercefoundry.domainlayer.payment.application.mapper.PaymentMapperImpl;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentCancellationExternalRefundUseCase;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentCancellationUseCase;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentCancellationVoidUseCase;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentAdminQueryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentAutoCancelReviewPort;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentAutoCancelStore;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentCancelPersistencePort;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentGatewayPort;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentRepositoryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PaymentAdminExternalRefundQueryResult;
import com.commercefoundry.domainlayer.payment.application.service.PaymentCancellationExternalRefundFacade;
import com.commercefoundry.domainlayer.payment.application.service.PaymentCancellationFacade;
import com.commercefoundry.domainlayer.payment.application.service.PaymentCancellationVoidFacade;
import com.commercefoundry.domainlayer.payment.application.service.processor.ManualRefundReconciliationProcessor;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentAutoCancelProcessor;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelExternalRefundProcessor;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelProcessor;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelVoidProcessor;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentGatewayProcessor;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentManualNoRefundProcessor;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentUnreconciledRefundProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAutoCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence.Statement;
import com.commercefoundry.global.config.PaymentServiceFeaturesConfig;
import com.commercefoundry.global.properties.PaymentCancelExternalRefundProperties;
import com.commercefoundry.global.properties.PaymentCancelVoidProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 결제사 대조 없는 환불 기록(#879)을 실제 DB 트랜잭션으로 본다 — 원장 행과 근거 행이 함께 남거나 함께 없음, 결제 불변, 기록 뒤 같은 결제의 다른 경로(결제 후 취소 ·
 * 무환불 판정 · 수동 봉인 · 자동 취소 · 대사 후보 · 어드민 합계). PG 는 부르지 않는다.
 */
@DataJpaTest
@ExtendWith(OutputCaptureExtension.class)
@Import({QuerydslConfigurer.class, PaymentServiceFeaturesConfig.class, PaymentMapperImpl.class, PaymentRepositoryAdapter.class,
    PaymentCancelPersistenceAdapter.class, PaymentAutoCancelPersistenceAdapter.class, ManualNoRefundEvidenceAdapter.class, UnreconciledRefundEvidenceAdapter.class,
    ManualRefundCandidateQueryAdapter.class, PaymentAdminCustomRepositoryImpl.class, PaymentAdminQueryAdapter.class, PaymentCancelProcessor.class,
    PaymentCancelVoidProcessor.class, PaymentCancelExternalRefundProcessor.class, PaymentUnreconciledRefundProcessor.class,
    PaymentManualNoRefundProcessor.class, PaymentAutoCancelProcessor.class, PaymentGatewayProcessor.class, ManualRefundReconciliationProcessor.class,
    PaymentCancellationFacade.class, PaymentCancellationVoidFacade.class, PaymentCancellationExternalRefundFacade.class, PaymentInternalPresenter.class,
    PaymentUnreconciledRefundContract.UnreconciledConfig.class})
@TestPropertySource(properties = {"spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
abstract class PaymentUnreconciledRefundContract {

    static final long AMOUNT = 10_000;
    /** 승인일(2026-10-21) 다음 날 — 실제 시계가 언제든 범위 안이다. */
    static final Statement EVIDENCE = new Statement(71, "합성 환불 사유", LocalDate.of(2026, 10, 22), "TEST-0001");

    @Autowired PaymentRepositoryPort payments;
    @Autowired PaymentCancelPersistencePort cancellations;
    @Autowired PaymentAutoCancelStore autoCancels;
    @Autowired PaymentCancelProcessor orderCancellations;
    @Autowired PaymentUnreconciledRefundProcessor unreconciled;
    @Autowired PaymentManualNoRefundProcessor manual;
    @Autowired PaymentAutoCancelProcessor automatic;
    @Autowired ManualRefundReconciliationProcessor reconciliation;
    @Autowired PaymentAdminQueryPort adminQueries;
    @Autowired PaymentCancellationUseCase orderFacade;
    @Autowired PaymentCancellationVoidUseCase voids;
    @Autowired PaymentCancellationExternalRefundUseCase externalRefunds;
    @Autowired PlatformTransactionManager transactions;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean PaymentGatewayPort gateway;
    @MockitoBean SnowflakeIdGenerator ids;
    @MockitoBean PaymentAutoCancelReviewPort reviews;

    @AfterEach
    void cleanup() {
        jdbc.update("delete from payment.payment_unreconciled_refund_evidence");
        jdbc.update("delete from payment.payment_manual_no_refund_evidence");
        jdbc.update("delete from payment.payment_auto_cancel");
        jdbc.update("delete from payment.payment_cancel");
        jdbc.update("delete from payment.payment");
    }

    void save(Payment payment) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> payments.save(payment));
    }

    /** PG 잔액으로 대조할 수 없는 결제. */
    static Payment virtualAccount() {
        return inProgress().approve(new PaymentApproval(PAYMENT_KEY, PaymentMethod.VIRTUAL_ACCOUNT, null, APPROVED_AT, "DONE", krw(129_000), null));
    }

    /** 유예 · 재전송 기간이 모두 지난 행을 만든다. */
    void settledRow(long claimId, Status status) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> cancellations.save(new PaymentCancel(claimId, PAYMENT_ID, krw(AMOUNT), Status.PENDING)));
        if (status == Status.REJECTED) {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> cancellations.save(cancellations.findByClaimId(claimId).orElseThrow().rejected()));
        }
        OffsetDateTime old = OffsetDateTime.now(ZoneOffset.UTC).minusDays(15);
        jdbc.update("update payment.payment_cancel set created_at = ?, updated_at = ? where claim_id = ?", old, old, claimId);
    }

    PaymentCancelExternalRefundResponse record(long claimId, Statement evidence) {
        return record(claimId, AMOUNT, evidence);
    }

    PaymentCancelExternalRefundResponse record(long claimId, long amount, Statement evidence) {
        return externalRefunds.recordExternalRefund(PAYMENT_ID, ORDER_ID, claimId, amount, CurrencyCode.KRW, Channel.OFF_PG, evidence);
    }

    Map<String, Object> paymentRow() {
        return jdbc.queryForMap("select * from payment.payment where id = ?", PAYMENT_ID);
    }

    int evidenceRows() {
        return jdbc.queryForObject("select count(*) from payment.payment_unreconciled_refund_evidence", Integer.class);
    }

    int noRefundEvidenceRows() {
        return jdbc.queryForObject("select count(*) from payment.payment_manual_no_refund_evidence", Integer.class);
    }

    @Test
    void recordsLedgerAndEvidenceTogetherAndKeepsPayment() {
        save(virtualAccount());
        var before = paymentRow();

        var first = record(42, EVIDENCE);

        assertThat(first.reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(first.pgReconciled()).isFalse();
        assertThat(first.retainedAmount().amount()).isEqualTo(119_000);
        assertThat(paymentRow()).isEqualTo(before);
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(Status.OFF_PG_REFUNDED);
            assertThat(row.amount()).isEqualTo(krw(AMOUNT));
        });
        assertThat(jdbc.queryForMap("select claim_id, payment_id, actor_id, reason, cast(refunded_on as varchar(10)) as refunded_on, transfer_reference"
            + " from payment.payment_unreconciled_refund_evidence")).containsEntry("claim_id", 42L).containsEntry("payment_id", PAYMENT_ID)
            .containsEntry("actor_id", 71L).containsEntry("reason", "합성 환불 사유").containsEntry("refunded_on", "2026-10-22")
            .containsEntry("transfer_reference", "TEST-0001");

        var stored = jdbc.queryForMap("select * from payment.payment_unreconciled_refund_evidence");
        for (Statement replayed : new Statement[] {EVIDENCE, null, new Statement(72, "다른 사유", EVIDENCE.refundedOn(), "TEST-0001")}) {
            var again = record(42, replayed);
            assertThat(again.reason()).isEqualTo("CLAIM_ALREADY_RECORDED");
            assertThat(again.pgReconciled()).isFalse();
        }
        assertThat(record(42, new Statement(71, "합성 환불 사유", EVIDENCE.refundedOn(), "TEST-0002")).reason()).isEqualTo("EVIDENCE_CONFLICT");
        assertThat(jdbc.queryForMap("select * from payment.payment_unreconciled_refund_evidence")).isEqualTo(stored);
        verifyNoInteractions(gateway);
    }

    @Test
    void recordsForUsdPayment() {
        Payment card = done();
        save(new Payment(card.id(), card.orderId(), card.memberId(), card.pgOrderId(), card.gateway(), Money.of(8_950, CurrencyCode.USD), card.orderName(),
            card.status(), card.paymentKey(), card.method(), card.easyPayProvider(), card.pgStatus(), card.approvalStartedAt(), card.approvedAt(), null, null,
            null, false, null, null, card.approvalIdempotencyKey(), null, null));

        var first = externalRefunds.recordExternalRefund(PAYMENT_ID, ORDER_ID, 42, 950, CurrencyCode.USD, Channel.OFF_PG, EVIDENCE);
        assertThat(first.reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(first.pgReconciled()).isFalse();
        assertThat(first.retainedAmount().amount()).isEqualTo(8_000);
        assertThat(first.retainedAmount().currency()).isEqualTo("USD");
        assertThat(externalRefunds.recordExternalRefund(PAYMENT_ID, ORDER_ID, 43, 8_001, CurrencyCode.USD, Channel.OFF_PG, EVIDENCE).reason())
            .isEqualTo("RETAINED_SHORT");

        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).singleElement()
            .satisfies(row -> assertThat(row.amount()).isEqualTo(Money.of(950, CurrencyCode.USD)));
        assertThat(evidenceRows()).isEqualTo(1);
        assertThat(adminQueries.findExternalRefundTotals(List.of(PAYMENT_ID))).containsExactly(
            new PaymentAdminExternalRefundQueryResult(PAYMENT_ID, Status.OFF_PG_REFUNDED, 950, 950, CurrencyCode.USD));
        verifyNoInteractions(gateway);
    }

    @Test
    void recordsForPartiallyCanceledPaymentWithinRemainder() {
        save(virtualAccount());
        orderCancellations.prepare(PAYMENT_ID, 41, krw(29_000));
        orderCancellations.complete(PAYMENT_ID, 41);
        var before = paymentRow();
        assertThat(before).containsEntry("status", "PARTIAL_CANCELED");

        assertThat(record(42, 100_001, EVIDENCE).reason()).isEqualTo("RETAINED_SHORT");
        var recorded = record(42, 100_000, EVIDENCE);

        assertThat(recorded.reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(recorded.paymentStatus().code()).isEqualTo("PARTIAL_CANCELED");
        assertThat(recorded.refundedAmount().amount()).isEqualTo(129_000);
        assertThat(recorded.retainedAmount().amount()).isZero();
        assertThat(paymentRow()).as("PG 밖 환불은 결제 상태를 바꾸지 않는다").isEqualTo(before);
        assertThat(evidenceRows()).isEqualTo(1);
        verifyNoInteractions(gateway);
    }

    /** 운영 예외 절차(payment-cancellation-ddl.md #879) — 마스킹한 값도 검증 규칙을 만족해 앱이 계속 읽는다. */
    @Test
    void maskedEvidenceStillAnswersReplays() {
        save(virtualAccount());
        record(42, EVIDENCE);

        jdbc.update("update payment.payment_unreconciled_refund_evidence set reason = '개인정보 마스킹', transfer_reference = 'MASKED-' || claim_id where claim_id = 42");

        assertThat(record(42, null).reason()).isEqualTo("CLAIM_ALREADY_RECORDED");
        assertThat(record(42, null).pgReconciled()).isFalse();
        assertThat(record(42, EVIDENCE).reason()).isEqualTo("EVIDENCE_CONFLICT");
    }

    @Test
    void laterPathsSeeTheRecordedRefund() {
        save(virtualAccount());
        record(42, EVIDENCE);

        // 결제 후 취소는 PG 없이 확정으로 답하고, 무환불 판정 · 수동 봉인은 환불됨이다
        assertThat(orderFacade.cancel(PAYMENT_ID, 42, AMOUNT, CurrencyCode.KRW, "42").claimId()).isEqualTo("42");
        assertThat(voids.voidCancellation(PAYMENT_ID, ORDER_ID, 42, AMOUNT, CurrencyCode.KRW).outcome()).isEqualTo("REFUNDED");
        assertThat(seal(42).outcome().name()).isEqualTo("REFUNDED");
        assertThat(noRefundEvidenceRows()).isZero();
        // 한도 · 대사 후보 · 어드민 합계
        assertThatThrownBy(() -> orderCancellations.prepare(PAYMENT_ID, 43, krw(119_001))).isInstanceOfSatisfying(PaymentException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.CANCELLATION_AMOUNT_INVALID));
        assertThat(record(43, 119_001, EVIDENCE).reason()).isEqualTo("RETAINED_SHORT");
        assertThat(reconciliation.candidates(0, null, 100).items())
            .containsExactly(new ManualRefundReconciliationInfo.Candidate(42, PAYMENT_ID, Status.OFF_PG_REFUNDED));
        assertThat(adminQueries.findExternalRefundTotals(List.of(PAYMENT_ID))).containsExactly(
            new PaymentAdminExternalRefundQueryResult(PAYMENT_ID, Status.OFF_PG_REFUNDED, AMOUNT, AMOUNT, CurrencyCode.KRW));
        // 대조 없는 기록이 있어도 다음 클레임을 막지 않는다
        assertThat(record(43, 119_000, EVIDENCE).reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        verifyNoInteractions(gateway);
    }

    @Test
    void automaticCancellationGoesToManualReviewAfterRecord() {
        save(virtualAccount().markOrderSyncFailed("ORDER_REJECTED"));
        automatic.enqueue(PAYMENT_ID);
        assertThat(record(42, EVIDENCE).reason()).isEqualTo("UNRECONCILED_EVIDENCE");

        assertThat(automatic.acquire(PAYMENT_ID)).isNull();

        assertThat(autoCancels.find(PAYMENT_ID).orElseThrow().state()).isEqualTo(PaymentAutoCancel.State.MANUAL_REVIEW);
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).hasSize(1);
        // 종결된 자동 취소는 다음 클레임을 막지 않는다
        assertThat(record(43, EVIDENCE).reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        verifyNoInteractions(gateway);
    }

    @ParameterizedTest(name = "기존 행 = {0}")
    @ValueSource(strings = {"NONE", "PENDING", "REJECTED"})
    void evidenceInsertFailureRollsBackLedgerRow(String existing, CapturedOutput output) {
        save(virtualAccount());
        if (!existing.equals("NONE")) {
            settledRow(42, Status.valueOf(existing));
        }
        var before = jdbc.queryForList("select * from payment.payment_cancel");
        var paymentBefore = paymentRow();
        jdbc.execute("alter table payment.payment_unreconciled_refund_evidence add constraint ck_test_actor check (actor_id <> 71)");
        try {
            assertThatThrownBy(() -> record(42, EVIDENCE)).isInstanceOf(DataIntegrityViolationException.class).hasNoCause()
                .hasMessageNotContainingAny("합성 환불 사유", "TEST-0001");
        } finally {
            jdbc.execute("alter table payment.payment_unreconciled_refund_evidence drop constraint ck_test_actor");
        }
        assertThat(jdbc.queryForList("select * from payment.payment_cancel")).isEqualTo(before);
        assertThat(evidenceRows()).isZero();
        assertThat(paymentRow()).isEqualTo(paymentBefore);
        assertThat(output.getAll()).doesNotContain("합성 환불 사유", "TEST-0001");

        // 원인이 사라지면 같은 요청으로 수렴한다
        assertThat(record(42, EVIDENCE).reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(cancellations.findByClaimId(42).orElseThrow().status()).isEqualTo(Status.OFF_PG_REFUNDED);
        assertThat(evidenceRows()).isEqualTo(1);
    }

    @Test
    void settledRejectionWithManualNoRefundEvidenceIsNotRecorded() {
        save(virtualAccount());
        settledRow(42, Status.REJECTED);
        assertThat(seal(42).sealed()).isTrue();

        assertThat(record(42, EVIDENCE).reason()).isEqualTo("CLAIM_VOIDED");

        assertThat(cancellations.findByClaimId(42).orElseThrow().status()).isEqualTo(Status.REJECTED);
        assertThat(evidenceRows()).isZero();
        assertThat(noRefundEvidenceRows()).isEqualTo(1);
    }

    @Test
    void storedEvidenceIsNeverUpdated() {
        save(virtualAccount());
        record(42, EVIDENCE);
        var stored = jdbc.queryForMap("select * from payment.payment_unreconciled_refund_evidence");

        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var row = entityManager.find(UnreconciledRefundEvidenceEntity.class, 42L);
            ReflectionTestUtils.setField(row, "transferReference", "TEST-9999");
            entityManager.flush();
        });

        assertThat(jdbc.queryForMap("select * from payment.payment_unreconciled_refund_evidence")).isEqualTo(stored);
    }

    PaymentCancelVoidInfo seal(long claimId) {
        return manual.seal(PAYMENT_ID, ORDER_ID, claimId, krw(AMOUNT), 71, ManualNoRefundEvidence.Source.PG_CONSOLE, "합성 확인 메모");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class UnreconciledConfig {
        @Bean Clock clock() {
            return Clock.systemUTC();
        }

        @Bean PaymentCancelVoidProperties paymentCancelVoidProperties() {
            return new PaymentCancelVoidProperties(Duration.ofSeconds(60));
        }

        @Bean PaymentCancelExternalRefundProperties paymentCancelExternalRefundProperties() {
            return new PaymentCancelExternalRefundProperties(null);
        }
    }
}
