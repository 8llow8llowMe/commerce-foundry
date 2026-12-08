package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancelLedger;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementGatewayPort;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminQueryProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementCollectProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementReconcileProcessor;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCalendar;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDetection;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentMethod;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * PostgreSQL 17 — 스냅숏 DDL 을 init script 로 적용하고 {@code ddl-auto=validate} 로 엔티티와 대조한다. 유니크 키 위반의 409 변환과 NOWAIT 잠금은 여기서만 본다.
 * Docker 없는 로컬은 건너뛰고 CI 에서는 실패한다 ({@link EnabledWithDockerOrOnCi}). 제약 위반은 시험 하나에 하나만 낸다 — PostgreSQL 은 첫 오류 뒤 트랜잭션을 중단한다.
 */
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=payment"})
class SettlementPersistencePostgresTest extends SettlementPersistenceContract {

    /** NOWAIT 가 듣지 않아 잠금을 기다리면 시험이 끝없이 매달리지 않고 이 시간에 끊긴다. */
    private static final int LOCK_ATTEMPT_TIMEOUT_SECONDS = 5;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/payment-schema.sql");

    @Autowired PlatformTransactionManager transactionManager;
    @Autowired SnowflakeIdGenerator ids;

    @Test
    @DisplayName("합성 USD 센트는 저장하되 KRW 요약과 부분취소 불일치 금액에서 제외한다")
    void keepsUsdCentsOutOfKrwSummaryAndCancellationMismatch() {
        Instant recordedAt = NOW.plus(Duration.ofDays(5));
        LocalDate cancelDate = SOLD_DATE.plusDays(1);
        String paymentKey = "fixture-mixed-payment";
        var krwApproval = settlementItem("fixture-krw-approval", paymentKey, SOLD_DATE, 129_000, 3_000, 125_700, CurrencyCode.KRW);
        var usdApproval = settlementItem("fixture-usd-approval", "fixture-usd-payment", SOLD_DATE, 8_950, 45, 8_905, CurrencyCode.USD);
        // 같은 결제키로 조회된 다른 통화의 취소가 KRW 누계에 들어가지 않는지 확인한다.
        var usdCancel = settlementItem("fixture-usd-cancel", paymentKey, SOLD_DATE, -45, -1, -44, CurrencyCode.USD);
        var krwFirstCancel = settlementItem("fixture-krw-cancel-1", paymentKey, cancelDate, -10_000, 0, -10_000, CurrencyCode.KRW);
        var krwSecondCancel = settlementItem("fixture-krw-cancel-2", paymentKey, cancelDate, -20_001, 0, -20_001, CurrencyCode.KRW);
        var krwCorrectedCancel = settlementItem("fixture-krw-cancel-2", paymentKey, cancelDate, -20_000, 0, -20_000, CurrencyCode.KRW);
        var gateway = mock(SettlementGatewayPort.class);
        when(gateway.fetchSettlements(SOLD_DATE)).thenReturn(List.of(krwApproval, usdApproval, usdCancel));
        when(gateway.fetchSettlements(cancelDate)).thenReturn(List.of(krwFirstCancel, krwSecondCancel), List.of(krwFirstCancel, krwCorrectedCancel));
        var collect = new SettlementCollectProcessor(gateway, itemPort, dayPort, ids, new PaymentSettlementProperties(true));
        var reconcile = new SettlementReconcileProcessor(dayPort, itemPort, mismatchPort, ids);
        var admin = new SettlementAdminQueryProcessor(adminQueryPort, Clock.fixed(recordedAt, ZoneOffset.UTC));
        var ledger = List.of(krwPartialCancelLedger(paymentKey));
        var daySearch = new SettlementDaySearchCommand(SOLD_DATE, SOLD_DATE);
        var mismatchSearch = new SettlementMismatchSearchCommand(null, null, SOLD_DATE, SOLD_DATE, 0, 20);

        long runId = collectDay(collect, SOLD_DATE, recordedAt);
        collectDay(collect, cancelDate, recordedAt);
        var result = reconcile.reconcile(reconcile.prepare(SOLD_DATE, runId), ledger, SettlementCalendar.today(recordedAt), recordedAt);
        em.flush();
        em.clear();

        assertThat(itemPort.findByPaymentKeys(List.of(paymentKey, usdApproval.paymentKey()))).filteredOn(item -> item.currency() == CurrencyCode.USD)
            .containsExactlyInAnyOrder(usdApproval, usdCancel);
        assertThat(dayPort.findBySoldDates(List.of(SOLD_DATE, cancelDate), CurrencyCode.USD)).isEmpty();
        assertThat(admin.searchDays(daySearch)).singleElement().satisfies(summary -> {
            assertThat(summary.currency()).isEqualTo(CurrencyCode.KRW);
            assertThat(summary.status()).isEqualTo(SettlementDayStatus.RECONCILED);
            assertThat(summary.itemCount()).isEqualTo(1);
            assertThat(summary.pgAmountTotal()).isEqualTo(129_000);
            assertThat(summary.feeTotal()).isEqualTo(3_000);
            assertThat(summary.payOutTotal()).isEqualTo(125_700);
            assertThat(summary.mismatchCount()).isEqualTo(1);
        });
        assertThat(result.newMismatchCount()).isEqualTo(1);
        var mismatches = admin.searchMismatches(mismatchSearch).getContent();
        assertThat(mismatches).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.type()).isEqualTo(SettlementMismatchType.CANCEL_TOTAL);
            assertThat(mismatch.status()).isEqualTo(SettlementMismatchStatus.OPEN);
            assertThat(mismatch.currency()).isEqualTo(CurrencyCode.KRW);
            assertThat(mismatch.expectedAmount()).isEqualTo(30_000);
            assertThat(mismatch.actualAmount()).isEqualTo(30_001);
            assertThat(mismatch.soldDate()).isEqualTo(SOLD_DATE);
        });
        long mismatchId = mismatches.getFirst().mismatchId();

        Instant retriedAt = recordedAt.plusSeconds(1);
        collectDay(collect, cancelDate, retriedAt);
        long retryRunId = collectDay(collect, SOLD_DATE, retriedAt);
        var retried = reconcile.reconcile(reconcile.prepare(SOLD_DATE, retryRunId), ledger, SettlementCalendar.today(retriedAt), retriedAt);
        em.flush();
        em.clear();

        assertThat(retried.newMismatchCount()).isZero();
        assertThat(retried.autoClearedCount()).isEqualTo(1);
        assertThat(itemPort.findByPaymentKeys(List.of(paymentKey, usdApproval.paymentKey()))).contains(usdApproval, usdCancel);
        assertThat(admin.searchDays(daySearch)).singleElement().satisfies(summary -> {
            assertThat(summary.itemCount()).isEqualTo(1);
            assertThat(summary.pgAmountTotal()).isEqualTo(129_000);
            assertThat(summary.feeTotal()).isEqualTo(3_000);
            assertThat(summary.payOutTotal()).isEqualTo(125_700);
            assertThat(summary.mismatchCount()).isZero();
        });
        assertThat(admin.searchMismatches(mismatchSearch).getContent()).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.mismatchId()).isEqualTo(mismatchId);
            assertThat(mismatch.status()).isEqualTo(SettlementMismatchStatus.RESOLVED);
            assertThat(mismatch.resolution()).isEqualTo(SettlementMismatchResolution.AUTO_CLEARED);
        });
    }

    private static long collectDay(SettlementCollectProcessor collect, LocalDate soldDate, Instant at) {
        long runId = collect.claim(soldDate, at).runId();
        collect.recordCollection(soldDate, runId, collect.fetch(soldDate), at);
        return runId;
    }

    private static PgSettlementItem settlementItem(String transactionKey, String paymentKey, LocalDate date, long amount, long fee, long payout, CurrencyCode currency) {
        return new PgSettlementItem(transactionKey, paymentKey, null, date, null, SettlementPaymentMethod.CARD, amount, fee, payout, currency, amount < 0, null);
    }

    private static PaymentLedgerEntry krwPartialCancelLedger(String paymentKey) {
        Money amount = Money.of(129_000, CurrencyCode.KRW);
        Money canceled = Money.of(30_000, CurrencyCode.KRW);
        Instant approvedAt = SettlementCalendar.startOf(SOLD_DATE).plusSeconds(1);
        Payment payment = Payment.ready(9_000_000_001L, 9_000_000_002L, 7_000_000_001L, amount, "합성 결제")
            .startApproval(paymentKey, "3f2b8c1e-6a4d-4e2f-9b1a-7c5d2e8f0a11", approvedAt.minusSeconds(1))
            .approve(new PaymentApproval(paymentKey, PaymentMethod.CARD, null, approvedAt, "DONE", amount, null))
            .recordCancellation(canceled);
        return new PaymentLedgerEntry(payment, new PaymentCancelLedger(canceled, canceled), SettlementCalendar.startOf(SOLD_DATE.plusDays(1)));
    }

    @Test
    @DisplayName("같은 매출일 · 통화를 다른 실행이 먼저 만들었으면((매출일, 통화) 유니크 키) 409 SETTLEMENT_002")
    void soldDateCurrencyUniqueKeyIsConflict() {
        dayPort.save(SettlementDay.claimed(41L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW));
        em.flush();

        assertThatThrownBy(() -> dayPort.save(SettlementDay.claimed(42L, SOLD_DATE, CurrencyCode.KRW, OTHER_RUN, NOW)))
            .isInstanceOfSatisfying(SettlementException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
    }

    @Test
    @DisplayName("다른 날짜의 대사가 같은 (결제키, 종류)를 먼저 넣었으면 409 SETTLEMENT_002 — 행이 둘이 되지 않는다")
    void paymentKeyTypeUniqueKeyIsConflict() {
        SettlementDetection detection = new SettlementDetection("tgen_contract_0001", 9_000_000_001L, SettlementMismatchType.AMOUNT, 129_000, 100_000);
        mismatchPort.saveAll(List.of(SettlementMismatch.open(51L, SOLD_DATE, detection, CurrencyCode.KRW, NOW)));
        em.flush();

        assertThatThrownBy(() -> mismatchPort.saveAll(List.of(SettlementMismatch.open(52L, SOLD_DATE.plusDays(1), detection, CurrencyCode.KRW, NOW))))
            .isInstanceOfSatisfying(SettlementException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("같은 매출일 행을 다른 실행이 잡고 있으면 기다리지 않고(NOWAIT) 바로 409 SETTLEMENT_002")
    void lockIsNowait() throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        TransactionTemplate lockAttempt = new TransactionTemplate(transactionManager);
        lockAttempt.setTimeout(LOCK_ATTEMPT_TIMEOUT_SECONDS);
        transaction.executeWithoutResult(status -> dayPort.save(SettlementDay.claimed(61L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW)));
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.executeQuery("select id from payment.settlement_day where sold_date = date '2026-11-20' and currency = 'KRW' for update").close();
                Instant started = Instant.now();
                Throwable thrown = catchThrowable(() -> lockAttempt.executeWithoutResult(status -> dayPort.lockBySoldDateAndCurrency(SOLD_DATE, CurrencyCode.KRW)));

                assertThat(thrown).isInstanceOfSatisfying(SettlementException.class,
                    exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
                assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(LOCK_ATTEMPT_TIMEOUT_SECONDS));
            } finally {
                blocker.rollback();
            }
        } finally {
            transaction.executeWithoutResult(status -> em.getEntityManager().createQuery("delete from SettlementDayEntity").executeUpdate());
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("스냅숏 DDL 의 check — MANUAL 은 관리자 · 사유가 모두 있어야 하고 그 밖의 해소는 둘 다 없어야 하며, resolution 은 AUTO_CLEARED · MANUAL 만 받는다")
    void manualFieldsAndResolutionChecksHoldInDatabase() throws Exception {
        // 별도 연결(자동 커밋) — 거절된 문장은 아무것도 남기지 않고, 앞 문장의 실패가 뒤 문장의 트랜잭션을 중단시키지도 않는다
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            for (String[] invalid : new String[][] {{"'MANUAL'", "null", "'확인함'"}, {"'MANUAL'", "9001", "null"}, {"'AUTO_CLEARED'", "9001", "null"},
                {"'AUTO_CLEARED'", "null", "'확인함'"}}) {
                assertThatThrownBy(() -> statement.executeUpdate(insertResolvedMismatch(invalid[0], invalid[1], invalid[2])))
                    .as("%s", String.join(" / ", invalid)).hasMessageContaining("ck_settlement_mismatch_manual_fields");
            }
            assertThatThrownBy(() -> statement.executeUpdate(insertResolvedMismatch("'OTHER'", "null", "null"))).hasMessageContaining("violates check constraint");
            try {
                assertThat(statement.executeUpdate(insertResolvedMismatch("'MANUAL'", "9001", "'확인함'"))).as("MANUAL 은 enum check 를 통과한다").isEqualTo(1);
                assertThat(statement.executeUpdate(insertResolvedMismatch("'AUTO_CLEARED'", "null", "null").replace("900001", "900002").replace("tgen_check_0001",
                    "tgen_check_0002"))).isEqualTo(1);
            } finally {
                statement.executeUpdate("delete from payment.settlement_mismatch where id in (900001, 900002)");
            }
        }
    }

    /** 해소한 행(RESOLVED)의 INSERT — 아이디 · 결제키는 고정 합성 값이다. 상태 check 는 통과하도록 resolved_at 을 채운다. */
    private static String insertResolvedMismatch(String resolution, String resolvedBy, String note) {
        return "insert into payment.settlement_mismatch (id, created_at, updated_at, actual_amount, currency, detected_at, expected_amount, type, payment_id, "
            + "payment_key, resolution, resolution_note, resolved_at, resolved_by, sold_date, status, version) values (900001, now(), now(), 1, 'KRW', now(), 2, "
            + "'AMOUNT', 5, 'tgen_check_0001', " + resolution + ", " + note + ", now(), " + resolvedBy + ", date '2026-11-20', 'RESOLVED', 0)";
    }
}
