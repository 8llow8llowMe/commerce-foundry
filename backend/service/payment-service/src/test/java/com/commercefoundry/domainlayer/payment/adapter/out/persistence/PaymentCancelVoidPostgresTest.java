package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import static com.commercefoundry.domainlayer.payment.support.PaymentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentAutoCancelStore;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentManualNoRefundProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence.Source;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAutoCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;
import static org.mockito.Mockito.verifyNoInteractions;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 무환불 봉인 계약(#691)을 PostgreSQL 로 돌리고, payment_cancel.status check 운영 스크립트 두 개를 검증한다 —
 * #691 VOIDED(4값) · #693 외부 확인 환불(6값). 컨테이너를 한 클래스가 공유하므로 스크립트 테스트는 끝에 언제나 6값으로 되돌린다.
 */
@Import({PaymentManualNoRefundProcessor.class, ManualNoRefundEvidenceAdapter.class, PaymentAutoCancelPersistenceAdapter.class})
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=payment"})
class PaymentCancelVoidPostgresTest extends PaymentCancelVoidContract {

    private static final String VOIDED_SCRIPT = "ddl/payment-cancel-voided-status.sql";
    private static final String EXTERNAL_REFUND_SCRIPT = "ddl/payment-cancel-external-refund-status.sql";
    private static final String PRE_691_CHECK = "status in ('PENDING','SUCCEEDED','REJECTED')";
    private static final String PRE_693_CHECK = "status in ('PENDING','SUCCEEDED','REJECTED','VOIDED')";

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/payment-schema.sql");
    @Autowired DataSource dataSource;
    @Autowired PaymentManualNoRefundProcessor manual;
    @Autowired PaymentAutoCancelStore autoCancels;

    @AfterEach
    void cleanupManualEvidence() {
        jdbc.update("delete from payment.payment_manual_no_refund_evidence");
        jdbc.update("delete from payment.payment_auto_cancel");
    }

    @Test
    void manualSealReplaysFirstEvidenceAndRejectsChangedFingerprint() {
        saveVirtualAccount();
        var paymentBefore = jdbc.queryForMap("select * from payment.payment where id = ?", PAYMENT_ID);

        var first = manualSeal(42, 71, "환불 내역 없음");

        assertThat(first.reason().name()).isEqualTo("MANUAL_CONFIRMATION");
        assertThat(first.sealed()).isTrue();
        assertThat(first.retainedAmount()).isEqualTo(krw(129_000));
        assertThat(manualSeal(42, 71, "환불 내역 없음")).isEqualTo(first);
        assertThatThrownBy(() -> manualSeal(42, 72, "환불 내역 없음"))
            .isInstanceOfSatisfying(PaymentException.class, e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.CANCELLATION_KEY_REUSED));
        assertThatThrownBy(() -> manualSeal(42, 71, "변경된 확인 메모"))
            .isInstanceOfSatisfying(PaymentException.class, e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.CANCELLATION_KEY_REUSED));
        assertThatThrownBy(() -> manual.seal(PAYMENT_ID, ORDER_ID, 42, krw(10_001), 71, Source.PG_CONSOLE, "환불 내역 없음"))
            .isInstanceOfSatisfying(PaymentException.class, e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.CANCELLATION_KEY_REUSED));
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(PaymentCancel.Status.VOIDED);
            assertThat(row.amount()).isEqualTo(krw(10_000));
        });
        assertThat(jdbc.queryForList("select actor_id, source, memo from payment.payment_manual_no_refund_evidence"))
            .singleElement().satisfies(row -> assertThat(row).containsEntry("actor_id", 71L)
                .containsEntry("source", "PG_CONSOLE").containsEntry("memo", "환불 내역 없음"));
        assertThat(jdbc.queryForMap("select * from payment.payment where id = ?", PAYMENT_ID)).isEqualTo(paymentBefore);
        verifyNoInteractions(gateway);
    }

    @Test
    void settledRejectionStaysAndIndependentRefundWinsOnReplay() {
        saveVirtualAccount();
        insertRaw(42, "REJECTED");
        jdbc.update("update payment.payment_cancel set amount = 10000, updated_at = '2000-01-01T00:00:00Z', version = 0 where claim_id = 42");
        var before = cancellations.findByClaimId(42).orElseThrow();
        assertThat(manualSeal(42, 71, "환불 내역 없음").sealed()).isTrue();
        assertThat(cancellations.findByClaimId(42)).contains(before);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            cancellations.lockPayment(PAYMENT_ID).orElseThrow();
            var rejected = cancellations.findByClaimId(42).orElseThrow();
            cancellations.recordExternalRefund(rejected.externallyRefunded(PaymentCancel.Status.OFF_PG_REFUNDED));
        });
        assertThat(manualSeal(42, 71, "환불 내역 없음").outcome().name()).isEqualTo("REFUNDED");
        verifyNoInteractions(gateway);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "42, PENDING, CLAIM_REFUND_PENDING",
        "42, REJECTED, REJECTION_SETTLING",
        "43, PENDING, OTHER_CANCEL_PENDING",
        "43, REJECTED, OTHER_CANCEL_SETTLING",
        "43, SUCCEEDED, LOCAL_LEDGER_MISMATCH"
    })
    void activeOrInconsistentLedgerDoesNotWrite(long existingClaim, String status, String expected) {
        saveVirtualAccount();
        insertRaw(existingClaim, status);
        // 고정 미래 시각은 느린 러너에서도 거절 정착 유예를 지나지 않는다.
        jdbc.update("update payment.payment_cancel set amount = 10000, updated_at = '2099-01-01T00:00:00Z' where claim_id = ?", existingClaim);
        var before = cancellations.findByPaymentId(PAYMENT_ID);

        assertThat(manualSeal(42, 71, "환불 내역 없음").reason().name()).isEqualTo(expected);
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from payment.payment_manual_no_refund_evidence", Integer.class)).isZero();
        verifyNoInteractions(gateway);
    }

    @Test
    void activeAutomaticIntentWithoutClaimIdBlocksSeal() {
        saveVirtualAccount();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            cancellations.lockPayment(PAYMENT_ID).orElseThrow();
            autoCancels.save(PaymentAutoCancel.intent(PAYMENT_ID, Instant.now()));
        });

        assertThat(manualSeal(42, 71, "환불 내역 없음").reason().name()).isEqualTo("AUTO_CANCEL_UNRESOLVED");
        assertThat(cancellations.findByClaimId(42)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from payment.payment_manual_no_refund_evidence", Integer.class)).isZero();
        verifyNoInteractions(gateway);
    }

    @Test
    void committedOrderSyncFailureBlocksSealBeforeAutomaticIntentExists() {
        save(inProgress().approve(new PaymentApproval(PAYMENT_KEY, PaymentMethod.VIRTUAL_ACCOUNT, null, APPROVED_AT, "DONE", krw(129_000), null))
            .markOrderSyncFailed("ORDER_REJECTED"));
        assertThat(autoCancels.find(PAYMENT_ID)).isEmpty();

        assertThat(manualSeal(42, 71, "환불 내역 없음").reason().name()).isEqualTo("AUTO_CANCEL_UNRESOLVED");
        assertThat(cancellations.findByClaimId(42)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from payment.payment_manual_no_refund_evidence", Integer.class)).isZero();
        verifyNoInteractions(gateway);
    }

    @Test
    void supportedPgNeverUsesManualSeal() {
        save(done());
        assertThat(manualSeal(42, 71, "환불 내역 없음").reason().name()).isEqualTo("PG_CHECK_SUPPORTED");
        assertThat(cancellations.findByClaimId(42)).isEmpty();
        verifyNoInteractions(gateway);
    }

    @Test
    void databaseEvidenceInsertFailureRollsBackVoidedRow() {
        saveVirtualAccount();
        var paymentBefore = jdbc.queryForMap("select * from payment.payment where id = ?", PAYMENT_ID);
        jdbc.execute("alter table payment.payment_manual_no_refund_evidence add constraint ck_test_actor check (actor_id <> 71)");
        try {
            assertThatThrownBy(() -> manualSeal(42, 71, "환불 내역 없음"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(cancellations.findByClaimId(42)).isEmpty();
            assertThat(jdbc.queryForObject("select count(*) from payment.payment_manual_no_refund_evidence", Integer.class)).isZero();
            assertThat(jdbc.queryForMap("select * from payment.payment where id = ?", PAYMENT_ID)).isEqualTo(paymentBefore);
        } finally {
            jdbc.execute("alter table payment.payment_manual_no_refund_evidence drop constraint ck_test_actor");
        }
        verifyNoInteractions(gateway);
    }

    @Test
    void simultaneousManualReplaysCommitOneLedgerRowAndOneEvidenceRow() throws Exception {
        saveVirtualAccount();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<String> request = () -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return manualSeal(42, 71, "환불 내역 없음").reason().name();
            };
            var first = pool.submit(request);
            var second = pool.submit(request);
            start.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo("MANUAL_CONFIRMATION");
            assertThat(second.get(15, TimeUnit.SECONDS)).isEqualTo("MANUAL_CONFIRMATION");
        }
        assertThat(cancellations.findByPaymentId(PAYMENT_ID)).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from payment.payment_manual_no_refund_evidence", Integer.class)).isEqualTo(1);
        verifyNoInteractions(gateway);
    }

    @Test
    void concurrentPreparationAndManualSealCommitOnlyOneClaimOutcome() throws Exception {
        saveVirtualAccount();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var sealing = pool.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return manualSeal(42, 71, "환불 내역 없음");
            });
            var preparing = pool.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                try {
                    orderCancellations.prepare(PAYMENT_ID, 42, krw(10_000));
                    return true;
                } catch (PaymentException e) {
                    assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.CANCELLATION_CONFLICT);
                    return false;
                }
            });
            start.countDown();
            var decision = sealing.get(15, TimeUnit.SECONDS);
            boolean prepared = preparing.get(15, TimeUnit.SECONDS);
            assertThat(decision.reason().name()).isEqualTo(prepared ? "CLAIM_REFUND_PENDING" : "MANUAL_CONFIRMATION");
            assertThat(cancellations.findByClaimId(42).orElseThrow().status())
                .isEqualTo(prepared ? PaymentCancel.Status.PENDING : PaymentCancel.Status.VOIDED);
            assertThat(jdbc.queryForObject("select count(*) from payment.payment_manual_no_refund_evidence", Integer.class))
                .isEqualTo(prepared ? 0 : 1);
        }
        verifyNoInteractions(gateway);
    }

    @Test
    void operationalEvidenceDdlPreservesExistingLedger() throws Exception {
        saveVirtualAccount();
        cancellations.insertVoided(PaymentCancel.voided(42, PAYMENT_ID, krw(10_000)));
        var before = cancellations.findByClaimId(42);
        jdbc.execute("drop table payment.payment_manual_no_refund_evidence");
        migrate("ddl/payment-manual-no-refund-evidence.sql");
        assertThat(cancellations.findByClaimId(42)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from payment.payment_manual_no_refund_evidence", Integer.class)).isZero();
        assertThat(manualSeal(42, 71, "환불 내역 없음").sealed()).isTrue();
        assertThat(cancellations.findByClaimId(42)).isEqualTo(before);
    }

    private void saveVirtualAccount() {
        save(inProgress().approve(new PaymentApproval(PAYMENT_KEY, PaymentMethod.VIRTUAL_ACCOUNT, null, APPROVED_AT, "DONE", krw(129_000), null)));
    }

    private com.commercefoundry.domainlayer.payment.application.info.PaymentCancelVoidInfo manualSeal(long claimId, long actorId, String memo) {
        return manual.seal(PAYMENT_ID, ORDER_ID, claimId, krw(10_000), actorId, Source.PG_CONSOLE, memo);
    }

    @Test
    void operationalScriptReplacesDefaultNamedStatusCheckAndCanRunTwice() throws Exception {
        save(done());
        // #691 이전 제약을 되살린다 — 스냅숏의 이름 없는 칼럼 check 는 PostgreSQL 기본 이름이다
        replaceStatusCheck(PRE_691_CHECK);
        try {
            // 미적용 상태의 봉인은 check 위반으로 실패한다 — 원장은 그대로다
            assertThatThrownBy(() -> cancellations.insertVoided(PaymentCancel.voided(42, PAYMENT_ID, krw(10_000))))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(cancellations.findByClaimId(42)).isEmpty();
            migrate(VOIDED_SCRIPT);
            migrate(VOIDED_SCRIPT);
            assertThat(validatedStatusChecks()).isEqualTo(1);
            cancellations.insertVoided(PaymentCancel.voided(42, PAYMENT_ID, krw(10_000)));
            assertThat(cancellations.findByClaimId(42).orElseThrow().status()).isEqualTo(PaymentCancel.Status.VOIDED);
            assertThatThrownBy(() -> insertRaw(43, "UNKNOWN_STATE")).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        } finally {
            // 여기서는 check 가 3값 또는 4값이다 — 같은 컨테이너의 다른 테스트를 위해 #693 스크립트로 6값을 되살린다.
            // VOIDED 스크립트는 다시 돌리지 않는다: 3·4값 어느 쪽이든 #693 스크립트 하나로 6값이 되고, 6값 위의 VOIDED 스크립트는 자기 점검이 막는다.
            migrate(EXTERNAL_REFUND_SCRIPT);
        }
    }

    @ParameterizedTest(name = "출발 check: {0}")
    @ValueSource(strings = {PRE_691_CHECK, PRE_693_CHECK})
    void externalRefundScriptWidensCheckFromThreeOrFourValuesAndCanRunAgainOverNewRows(String startingCheck) throws Exception {
        save(done());
        replaceStatusCheck(startingCheck);
        try {
            // 미적용 상태에서는 새 상태를 쓸 수 없다 — 애플리케이션보다 DDL 이 먼저인 이유
            assertThatThrownBy(() -> insertRaw(41, "EXTERNAL_PG_REFUNDED")).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(cancellations.findByPaymentId(PAYMENT_ID)).isEmpty();
            migrate(EXTERNAL_REFUND_SCRIPT);
            assertThat(validatedStatusChecks()).isEqualTo(1);
            insertRaw(41, "EXTERNAL_PG_REFUNDED");
            insertRaw(42, "OFF_PG_REFUNDED");
            cancellations.insertVoided(PaymentCancel.voided(43, PAYMENT_ID, krw(1)));
            // 새 상태 행이 있어도 다시 실행할 수 있다 — 최종 check 가 기존 값을 모두 포함한다
            migrate(EXTERNAL_REFUND_SCRIPT);
            assertThat(validatedStatusChecks()).isEqualTo(1);
            assertThat(statusCheckDefinition()).contains("'PENDING'", "'SUCCEEDED'", "'REJECTED'", "'VOIDED'", "'EXTERNAL_PG_REFUNDED'", "'OFF_PG_REFUNDED'");
            assertThat(cancellations.findByPaymentId(PAYMENT_ID)).extracting(PaymentCancel::status).containsExactlyInAnyOrder(
                PaymentCancel.Status.EXTERNAL_PG_REFUNDED, PaymentCancel.Status.OFF_PG_REFUNDED, PaymentCancel.Status.VOIDED);
            assertThatThrownBy(() -> insertRaw(44, "UNKNOWN_STATE")).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        } finally {
            jdbc.update("delete from payment.payment_cancel");
            migrate(EXTERNAL_REFUND_SCRIPT);
        }
    }

    @ParameterizedTest(name = "외부 환불 행 있음={0}")
    @ValueSource(booleans = {false, true})
    void voidedScriptRefusesToNarrowExternalRefundCheck(boolean withExternalRefundRow) throws Exception {
        // 적용 순서를 거꾸로 돌리면(#693 뒤 #691 재실행) 자기 점검이 DROP 전에 P0001 로 막는다 — 행이 없어도 6값이 4값으로 조용히 줄지 않는다
        save(done());
        if (withExternalRefundRow) {
            insertRaw(41, "OFF_PG_REFUNDED");
        }
        String before = statusCheckDefinition();
        try {
            assertThatThrownBy(() -> migrate(VOIDED_SCRIPT)).isInstanceOfSatisfying(SQLException.class,
                failure -> assertThat(failure.getSQLState()).isEqualTo("P0001"));
            assertThat(statusCheckDefinition()).isEqualTo(before).contains("'EXTERNAL_PG_REFUNDED'", "'OFF_PG_REFUNDED'");
            assertThat(validatedStatusChecks()).isEqualTo(1);
            insertRaw(42, "EXTERNAL_PG_REFUNDED");
        } finally {
            jdbc.update("delete from payment.payment_cancel");
            migrate(EXTERNAL_REFUND_SCRIPT);
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {VOIDED_SCRIPT, EXTERNAL_REFUND_SCRIPT})
    void selfCheckRefusesUnexpectedConstraintNameAndChangesNothing(String script) throws Exception {
        jdbc.execute("alter table payment.payment_cancel rename constraint payment_cancel_status_check to payment_cancel_status_check_legacy");
        String definition = "select pg_get_constraintdef(oid) from pg_constraint where conrelid='payment.payment_cancel'::regclass"
            + " and conname='payment_cancel_status_check_legacy'";
        String before = jdbc.queryForObject(definition, String.class);
        try {
            // 자기 점검(DO 블록)이 DROP 전에 실패하고 트랜잭션이 롤백된다 — 이름이 다른 제약을 지우거나 둘을 만들지 않는다
            assertThatThrownBy(() -> migrate(script)).isInstanceOfSatisfying(SQLException.class,
                failure -> assertThat(failure.getSQLState()).isEqualTo("P0001"));
            assertThat(jdbc.queryForObject(definition, String.class)).isEqualTo(before);
            assertThat(jdbc.queryForObject("select count(*) from pg_constraint where conrelid='payment.payment_cancel'::regclass"
                + " and contype='c' and pg_get_constraintdef(oid) ilike '%status%'", Long.class)).isEqualTo(1);
        } finally {
            jdbc.execute("alter table payment.payment_cancel rename constraint payment_cancel_status_check_legacy to payment_cancel_status_check");
        }
    }

    private void replaceStatusCheck(String check) {
        jdbc.execute("alter table payment.payment_cancel drop constraint payment_cancel_status_check");
        jdbc.execute("alter table payment.payment_cancel add constraint payment_cancel_status_check check (" + check + ")");
    }

    private void insertRaw(long claimId, String status) {
        jdbc.update("insert into payment.payment_cancel (claim_id, created_at, updated_at, amount, currency, payment_id, status)"
            + " values (?, now(), now(), 1, 'KRW', ?, ?)", claimId, PAYMENT_ID, status);
    }

    private long validatedStatusChecks() {
        return jdbc.queryForObject("select count(*) from pg_constraint where conrelid='payment.payment_cancel'::regclass"
            + " and conname='payment_cancel_status_check' and convalidated", Long.class);
    }

    private String statusCheckDefinition() {
        return jdbc.queryForObject("select pg_get_constraintdef(oid) from pg_constraint where conrelid='payment.payment_cancel'::regclass"
            + " and conname='payment_cancel_status_check'", String.class);
    }

    private void migrate(String script) throws Exception {
        String sql;
        try (var input = getClass().getClassLoader().getResourceAsStream(script)) {
            assertThat(input).isNotNull();
            sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        // 운영 스크립트의 BEGIN/COMMIT 이 한 물리 커넥션에서 돌아야 한다.
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            try {
                statement.execute(sql);
            } catch (SQLException failure) {
                statement.execute("rollback");
                throw failure;
            }
        }
    }
}
