package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import static com.commercefoundry.domainlayer.payment.support.PaymentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Channel;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelExternalRefundProcessor.Decided;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAutoCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancelLedger;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 대조 없는 환불 기록 계약(#879)을 PostgreSQL 로 돌리고 경합을 본다. {@link #race} 는 앞 작업이 커밋 전에 멈춘 동안 뒤 작업이 실제로 DB 잠금에서 기다리는 것을
 * 확인한 뒤 풀어 준다 — 두 순서를 모두 정해 놓고 본다. 나머지는 두 요청을 동시에 출발시킨다.
 */
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=payment"})
class PaymentUnreconciledRefundPostgresTest extends PaymentUnreconciledRefundContract {

    private static final long OTHER_PAYMENT = PAYMENT_ID + 1;

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/payment-schema.sql");
    @Autowired DataSource dataSource;

    private record Raced<A, B>(A first, B second) { }

    /** 앞 작업은 바깥 트랜잭션 안에서 끝낸 뒤 커밋을 미룬다. 뒤 작업이 잠금 대기에 들어간 것을 보고 커밋한다. */
    private <A, B> Raced<A, B> race(Callable<A> first, Callable<B> second) throws Exception {
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                try {
                    A result = first.call();
                    held.countDown();
                    assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                    return result;
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
            try {
                assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
                var b = pool.submit(second);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (lockWaiters() == 0 && System.nanoTime() < deadline) {
                    Thread.sleep(20);
                }
                assertThat(lockWaiters()).as("뒤 작업이 잠금 대기 중").isPositive();
                release.countDown();
                return new Raced<>(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
    }

    private <T> List<T> together(Callable<T> one, Callable<T> two) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var futures = List.of(one, two).stream().map(task -> pool.submit(() -> {
                ready.countDown();
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return task.call();
            })).toList();
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(futures.get(0).get(15, TimeUnit.SECONDS), futures.get(1).get(15, TimeUnit.SECONDS));
        } finally {
            start.countDown();
        }
    }

    private int lockWaiters() {
        return jdbc.queryForObject("select count(*)::int from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'", Integer.class);
    }

    /** Facade 는 바깥 트랜잭션을 거절하므로(NEVER) 경합의 앞 작업은 Processor 를 직접 부른다. */
    private PaymentCancelExternalRefundInfo decide(long paymentId, long claimId, long amount) {
        long orderId = paymentId == PAYMENT_ID ? ORDER_ID : ORDER_ID + 1;
        return ((Decided) unreconciled.inspectOrRecord(paymentId, orderId, claimId, krw(amount), Channel.OFF_PG, EVIDENCE)).info();
    }

    private PaymentErrorCode errorOf(Runnable call) {
        try {
            call.run();
            return null;
        } catch (PaymentException refused) {
            return refused.getErrorCode();
        }
    }

    private void assertWithinPaid() {
        assertThat(PaymentCancelLedger.of(cancellations.findByPaymentId(PAYMENT_ID), CurrencyCode.KRW).refundedTotal().amount()).isLessThanOrEqualTo(129_000);
    }

    @RepeatedTest(5)
    void sameClaimAtOnceLeavesOneLedgerRowAndOneEvidenceRow() throws Exception {
        save(virtualAccount());

        var results = together(() -> record(42, EVIDENCE), () -> record(42, EVIDENCE));

        assertThat(results).extracting(r -> r.outcome()).containsOnly("RECORDED");
        assertThat(results).extracting(r -> r.reason()).containsExactlyInAnyOrder("UNRECONCILED_EVIDENCE", "CLAIM_ALREADY_RECORDED");
        assertThat(results).extracting(r -> r.pgReconciled()).containsOnly(false);
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).singleElement().satisfies(row -> assertThat(row.status()).isEqualTo(Status.OFF_PG_REFUNDED));
        assertThat(evidenceRows()).isEqualTo(1);
        verifyNoInteractions(gateway);
    }

    @RepeatedTest(5)
    void twoClaimsExceedingPaidAtOnceRecordOnlyOne() throws Exception {
        save(virtualAccount());

        var results = together(() -> record(42, 70_000, EVIDENCE), () -> record(43, 70_000, EVIDENCE));

        assertThat(results).extracting(r -> r.reason()).containsExactlyInAnyOrder("UNRECONCILED_EVIDENCE", "RETAINED_SHORT");
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).hasSize(1);
        assertThat(evidenceRows()).isEqualTo(1);
        assertWithinPaid();
    }

    @Test
    void waitingRequestSeesWhatTheFirstCommitted() throws Exception {
        save(virtualAccount());
        var same = race(() -> decide(PAYMENT_ID, 42, 70_000), () -> record(42, 70_000, EVIDENCE));
        assertThat(same.first().reason().name()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(same.second().reason()).isEqualTo("CLAIM_ALREADY_RECORDED");

        cleanup();
        save(virtualAccount());
        var exceeding = race(() -> decide(PAYMENT_ID, 42, 70_000), () -> record(43, 70_000, EVIDENCE));
        assertThat(exceeding.first().reason().name()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(exceeding.second().reason()).isEqualTo("RETAINED_SHORT");
        assertThat(evidenceRows()).isEqualTo(1);
        assertWithinPaid();
    }

    @ParameterizedTest(name = "준비하는 claimId = {0}")
    @ValueSource(longs = {42, 43})
    void orderCancellationPreparationAndRecordNeverBothSpendTheSameMoney(long preparedClaim) throws Exception {
        // 준비가 먼저 — PENDING 이 남아 기록은 미확정이다
        save(virtualAccount());
        var prepareFirst = race(() -> orderCancellations.prepare(PAYMENT_ID, preparedClaim, krw(70_000)), () -> record(42, 70_000, EVIDENCE));
        assertThat(prepareFirst.second().reason()).isEqualTo(preparedClaim == 42 ? "CLAIM_REFUND_PENDING" : "OTHER_CANCEL_PENDING");
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).singleElement().satisfies(row -> assertThat(row.status()).isEqualTo(Status.PENDING));
        assertThat(evidenceRows()).isZero();

        // 기록이 먼저 — 같은 클레임의 준비는 확정된 행을 받고(PG 없음), 다른 클레임은 한도 초과다
        cleanup();
        save(virtualAccount());
        var recordFirst = race(() -> decide(PAYMENT_ID, 42, 70_000),
            () -> errorOf(() -> assertThat(orderCancellations.prepare(PAYMENT_ID, preparedClaim, krw(70_000)).cancel().status()).isEqualTo(Status.OFF_PG_REFUNDED)));
        assertThat(recordFirst.first().reason().name()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(recordFirst.second()).isEqualTo(preparedClaim == 42 ? null : PaymentErrorCode.CANCELLATION_AMOUNT_INVALID);
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).singleElement().satisfies(row -> assertThat(row.status()).isEqualTo(Status.OFF_PG_REFUNDED));
        verifyNoInteractions(gateway);
    }

    @ParameterizedTest(name = "정착한 REJECTED 행 있음={0}")
    @ValueSource(booleans = {false, true})
    void manualSealAndRecordLeaveOnlyOneKindOfEvidence(boolean rejected) throws Exception {
        save(virtualAccount());
        if (rejected) {
            settledRow(42, Status.REJECTED);
        }
        var sealFirst = race(() -> seal(42), () -> record(42, EVIDENCE));
        assertThat(sealFirst.first().sealed()).isTrue();
        assertThat(sealFirst.second().reason()).isEqualTo("CLAIM_VOIDED");
        assertThat(noRefundEvidenceRows()).isEqualTo(1);
        assertThat(evidenceRows()).isZero();

        cleanup();
        save(virtualAccount());
        if (rejected) {
            settledRow(42, Status.REJECTED);
        }
        var recordFirst = race(() -> decide(PAYMENT_ID, 42, AMOUNT), () -> seal(42));
        assertThat(recordFirst.first().reason().name()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(recordFirst.second().outcome().name()).isEqualTo("REFUNDED");
        assertThat(noRefundEvidenceRows()).isZero();
        assertThat(evidenceRows()).isEqualTo(1);
        assertThat(cancellations.findByClaimId(42).orElseThrow().status()).isEqualTo(Status.OFF_PG_REFUNDED);
    }

    @Test
    void automaticCancellationAndRecordNeverBothProceed() throws Exception {
        given(ids.generateId()).willReturn(9_900_000_001L);

        // 기록이 먼저 — 잠금을 기다린 자동 취소는 PG 밖 환불을 보고 수동 검토로 간다
        save(virtualAccount().markOrderSyncFailed("ORDER_REJECTED"));
        automatic.enqueue(PAYMENT_ID);
        var recordFirst = race(() -> decide(PAYMENT_ID, 42, AMOUNT), () -> automatic.acquire(PAYMENT_ID));
        assertThat(recordFirst.first().reason().name()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(recordFirst.second()).isNull();
        assertThat(autoCancels.find(PAYMENT_ID).orElseThrow().state()).isEqualTo(PaymentAutoCancel.State.MANUAL_REVIEW);
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).singleElement().satisfies(row -> assertThat(row.status()).isEqualTo(Status.OFF_PG_REFUNDED));
        assertThat(evidenceRows()).isEqualTo(1);

        // 자동 취소가 먼저 — PENDING 이 남아 기록은 미확정이다
        cleanup();
        save(virtualAccount().markOrderSyncFailed("ORDER_REJECTED"));
        automatic.enqueue(PAYMENT_ID);
        assertThat(automatic.acquire(PAYMENT_ID)).isNotNull();
        assertThat(record(42, EVIDENCE).reason()).isEqualTo("OTHER_CANCEL_PENDING");
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).singleElement().satisfies(row -> assertThat(row.status()).isEqualTo(Status.PENDING));
        assertThat(evidenceRows()).isZero();
        verifyNoInteractions(gateway);
    }

    @Test
    void sameClaimOnTwoPaymentsLeavesOneRecordAndOne012() throws Exception {
        save(virtualAccount());
        save(ready(OTHER_PAYMENT, ORDER_ID + 1).startApproval("tgen_20261021000000wxyzQRST", "6a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", STARTED_AT)
            .approve(new PaymentApproval("tgen_20261021000000wxyzQRST",
                PaymentMethod.VIRTUAL_ACCOUNT, null, APPROVED_AT, "DONE", krw(129_000), null)));

        // 결제가 달라 결제 행 잠금은 겹치지 않는다 — claim_id 기본 키에서 기다렸다가 진다
        var raced = race(() -> decide(PAYMENT_ID, 42, AMOUNT), () -> errorOf(() -> decide(OTHER_PAYMENT, 42, AMOUNT)));

        assertThat(raced.first().reason().name()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(raced.second()).isEqualTo(PaymentErrorCode.PAYMENT_REQUEST_CONFLICT);
        assertThat(cancellations.findByClaimId(42).orElseThrow().paymentId()).isEqualTo(PAYMENT_ID);
        assertThat(cancellations.findByPaymentId(OTHER_PAYMENT)).isEmpty();
        assertThat(evidenceRows()).isEqualTo(1);
    }

    @Test
    void operationalDdlCreatesTableWithoutTouchingLedger() throws Exception {
        save(virtualAccount());
        settledRow(42, Status.REJECTED);
        PaymentCancel before = cancellations.findByClaimId(42).orElseThrow();
        jdbc.execute("drop table payment.payment_unreconciled_refund_evidence");
        String sql;
        try (var input = getClass().getClassLoader().getResourceAsStream("ddl/payment-unreconciled-refund-evidence.sql")) {
            assertThat(input).isNotNull();
            sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        // 운영 스크립트의 BEGIN/COMMIT 이 한 물리 커넥션에서 돌아야 한다.
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
        assertThat(cancellations.findByClaimId(42)).contains(before);
        assertThat(evidenceRows()).isZero();
        assertThat(record(42, EVIDENCE).reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(evidenceRows()).isEqualTo(1);

        // 다시 돌리면 실패하고 이미 있는 근거는 그대로다
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            assertThatThrownBy(() -> statement.execute(sql)).hasMessageContaining("already exists");
            statement.execute("rollback");
        }
        assertThat(evidenceRows()).isEqualTo(1);
    }
}
