package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancelLedger;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.presenter.SettlementAdminPresenter;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.PgSettlementItemEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.PgSettlementItemRepository;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.SettlementDayRepository;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.custom.SettlementMismatchCustomRepository;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementDayAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementGatewayPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementDayAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementDayAdminQueryResult.PayoutSchedule;
import com.commercefoundry.domainlayer.settlement.application.service.SettlementAdminFacade;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminAuditProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminQueryProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementCollectProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementMismatchResolveProcessor;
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
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * PostgreSQL 17 — 스냅숏 DDL 을 init script 로 적용하고 {@code ddl-auto=validate} 로 엔티티와 대조한다. 유니크 키 위반의 409 변환과 NOWAIT 잠금은 여기서만 본다.
 * Docker 없는 로컬은 건너뛰고 CI 에서는 실패한다 ({@link EnabledWithDockerOrOnCi}). 제약 위반은 시험 하나에 하나만 낸다 — PostgreSQL 은 첫 오류 뒤 트랜잭션을 중단한다.
 */
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(SettlementTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=payment"})
class SettlementPersistencePostgresTest extends SettlementPersistenceContract {

    /** NOWAIT 가 듣지 않아 잠금을 기다리면 시험이 끝없이 매달리지 않고 이 시간에 끊긴다. */
    private static final int LOCK_ATTEMPT_TIMEOUT_SECONDS = 5;

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = SettlementTestPostgres.instance();

    @Autowired PlatformTransactionManager transactionManager;
    @Autowired SnowflakeIdGenerator ids;
    @Autowired SettlementDayRepository dayRepository;
    @Autowired PgSettlementItemRepository itemRepository;
    @Autowired SettlementMismatchCustomRepository mismatchRepository;

    @BeforeAll
    static void checkBeforeClass(@Autowired DataSource dataSource) {
        SettlementTestPostgres.assertEmpty(new JdbcTemplate(dataSource));
    }

    @AfterAll
    static void checkAfterClass(@Autowired DataSource dataSource) {
        SettlementTestPostgres.assertEmpty(new JdbcTemplate(dataSource));
    }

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

    @Test
    @DisplayName("지급 예정일은 매출일 범위 밖도 오름차순으로 한 번씩 싣고 다른 통화는 제외한다. 재수집 · 실행 실패에도 마지막 성공을 관측한다")
    void payoutScheduleUsesLastSuccessfulKrwItems() {
        LocalDate earlier = SOLD_DATE.plusDays(3);
        LocalDate later = SOLD_DATE.plusDays(6);
        String paymentKey = "fixture-payout";
        var gateway = mock(SettlementGatewayPort.class);
        var transactions = List.of(
            settlementItem("payout-later", paymentKey, SOLD_DATE, later, 4_000, 100, 3_900, CurrencyCode.KRW),
            settlementItem("payout-earlier", paymentKey, SOLD_DATE, earlier, 2_000, 100, 1_900, CurrencyCode.KRW),
            settlementItem("payout-later-again", paymentKey, SOLD_DATE, later, -1_000, 0, -1_000, CurrencyCode.KRW),
            settlementItem("payout-undated", paymentKey, SOLD_DATE, 3_000, 100, 2_900, CurrencyCode.KRW),
            settlementItem("payout-usd", paymentKey, SOLD_DATE, later.plusDays(1), 895, 45, 850, CurrencyCode.USD));
        when(gateway.fetchSettlements(SOLD_DATE)).thenReturn(transactions);
        var collect = new SettlementCollectProcessor(gateway, itemPort, dayPort, ids, new PaymentSettlementProperties(true));
        PayoutSchedule expected = new PayoutSchedule(List.of(earlier, later), 1);

        collectDay(collect, SOLD_DATE, NOW);
        Instant recollectedAt = NOW.plusSeconds(60);
        collectDay(collect, SOLD_DATE, recollectedAt);
        em.flush();
        em.clear();

        assertThat(itemRepository.findAllByPaymentKeyIn(List.of(paymentKey))).hasSize(5)
            .extracting(PgSettlementItemEntity::getCollectedAt).containsOnly(NOW);
        long runId = collect.claim(SOLD_DATE, recollectedAt.plusSeconds(60)).runId();
        assertThat(adminQueryPort.findDays(SOLD_DATE, SOLD_DATE, CurrencyCode.KRW))
            .extracting(SettlementDayAdminQueryResult::status, SettlementDayAdminQueryResult::collectedAt, SettlementDayAdminQueryResult::payoutSchedule)
            .containsExactly(tuple(SettlementDayStatus.COLLECTING, recollectedAt, expected));

        collect.recordFailure(SOLD_DATE, runId);
        assertThat(adminQueryPort.findDays(SOLD_DATE, SOLD_DATE, CurrencyCode.KRW))
            .extracting(SettlementDayAdminQueryResult::status, SettlementDayAdminQueryResult::collectedAt, SettlementDayAdminQueryResult::payoutSchedule)
            .containsExactly(tuple(SettlementDayStatus.FAILED, recollectedAt, expected));
    }

    @Test
    @DisplayName("요약 행 없음, 첫 수집 대기 · 실패, 성공 0건, 지급 예정일 없는 성공 거래를 구분한다")
    void payoutScheduleDistinguishesMissingAndEmptyObservations() {
        LocalDate collecting = SOLD_DATE.minusDays(1);
        LocalDate failed = SOLD_DATE.minusDays(2);
        LocalDate empty = SOLD_DATE.minusDays(3);
        LocalDate missing = SOLD_DATE.minusDays(4);
        var gateway = mock(SettlementGatewayPort.class);
        when(gateway.fetchSettlements(empty)).thenReturn(List.of());
        when(gateway.fetchSettlements(SOLD_DATE)).thenReturn(List.of(
            settlementItem("payout-all-undated", "fixture-undated", SOLD_DATE, 5_000, 30, 4_970, CurrencyCode.KRW)));
        var collect = new SettlementCollectProcessor(gateway, itemPort, dayPort, ids, new PaymentSettlementProperties(true));

        collect.claim(collecting, NOW);
        collect.recordFailure(failed, collect.claim(failed, NOW).runId());
        collectDay(collect, empty, NOW);
        collectDay(collect, SOLD_DATE, NOW);
        em.flush();
        em.clear();

        assertThat(adminQueryPort.findDays(missing, SOLD_DATE, CurrencyCode.KRW)).extracting(SettlementDayAdminQueryResult::soldDate,
            SettlementDayAdminQueryResult::status, SettlementDayAdminQueryResult::payoutSchedule).containsExactly(
                tuple(SOLD_DATE, SettlementDayStatus.COLLECTED, new PayoutSchedule(List.of(), 1)),
                tuple(collecting, SettlementDayStatus.COLLECTING, null),
                tuple(failed, SettlementDayStatus.FAILED, null),
                tuple(empty, SettlementDayStatus.COLLECTED, new PayoutSchedule(List.of(), 0)));
    }

    @Test
    @DisplayName("거래키가 다른 매출일로 이동하면 기존 매출일의 금액·시각은 보존하고 지급 예정일이 일부만 모인 관측은 비운다")
    void payoutScheduleRejectsPartialSnapshotAfterTransactionMoves() {
        LocalDate newSoldDate = SOLD_DATE.plusDays(1);
        LocalDate paidOutDate = SOLD_DATE.plusDays(4);
        LocalDate newPaidOutDate = newSoldDate.plusDays(5);
        String paymentKey = "fixture-moved";
        var gateway = mock(SettlementGatewayPort.class);
        when(gateway.fetchSettlements(SOLD_DATE)).thenReturn(List.of(
            settlementItem("payout-movable", paymentKey, SOLD_DATE, paidOutDate, 4_000, 100, 3_900, CurrencyCode.KRW),
            settlementItem("payout-retained", paymentKey, SOLD_DATE, paidOutDate, 2_000, 100, 1_900, CurrencyCode.KRW)));
        when(gateway.fetchSettlements(newSoldDate)).thenReturn(List.of(
            settlementItem("payout-movable", paymentKey, newSoldDate, newPaidOutDate, 4_000, 100, 3_900, CurrencyCode.KRW)));
        var collect = new SettlementCollectProcessor(gateway, itemPort, dayPort, ids, new PaymentSettlementProperties(true));

        collectDay(collect, SOLD_DATE, NOW);
        assertThat(adminQueryPort.findDays(SOLD_DATE, SOLD_DATE, CurrencyCode.KRW)).singleElement()
            .extracting(SettlementDayAdminQueryResult::payoutSchedule).isEqualTo(new PayoutSchedule(List.of(paidOutDate), 0));
        collectDay(collect, newSoldDate, NOW.plusSeconds(60));
        em.flush();
        em.clear();

        List<SettlementDayAdminQueryResult> days = adminQueryPort.findDays(SOLD_DATE, newSoldDate, CurrencyCode.KRW);
        assertThat(days).extracting(SettlementDayAdminQueryResult::soldDate, SettlementDayAdminQueryResult::payoutSchedule)
            .containsExactly(tuple(newSoldDate, new PayoutSchedule(List.of(newPaidOutDate), 0)), tuple(SOLD_DATE, null));
        SettlementDayAdminQueryResult original = days.getLast();
        assertThat(original.itemCount()).isEqualTo(2);
        assertThat(original.pgAmountTotal()).isEqualTo(6_000);
        assertThat(original.feeTotal()).isEqualTo(200);
        assertThat(original.payOutTotal()).isEqualTo(5_800);
        assertThat(original.collectedAt()).isEqualTo(NOW);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("두 조회 사이에 거래 수와 금액이 같은 재수집이 커밋되어도 한 응답은 같은 수집의 요약과 지급 예정일을 담는다")
    void payoutScheduleReadsSameSnapshotAsDaySummary() {
        LocalDate soldDate = SOLD_DATE.minusDays(20);
        LocalDate paidOutDate = soldDate.plusDays(3);
        LocalDate newPaidOutDate = paidOutDate.plusDays(2);
        Instant recollectedAt = NOW.plusSeconds(60);
        var gateway = mock(SettlementGatewayPort.class);
        when(gateway.fetchSettlements(soldDate)).thenReturn(
            List.of(settlementItem("payout-snapshot", "fixture-snapshot", soldDate, paidOutDate, 4_000, 100, 3_900, CurrencyCode.KRW)),
            List.of(settlementItem("payout-snapshot", "fixture-snapshot", soldDate, newPaidOutDate, 4_000, 100, 3_900, CurrencyCode.KRW)));
        var collect = new SettlementCollectProcessor(gateway, itemPort, dayPort, ids, new PaymentSettlementProperties(true));
        TransactionTemplate writer = new TransactionTemplate(transactionManager);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        // 첫 요약 조회가 끝난 뒤 재수집을 커밋하고 실제 집계 질의를 실행한다.
        var interleavedItems = mock(PgSettlementItemRepository.class);
        when(interleavedItems.findPayoutDateCounts(List.of(soldDate), CurrencyCode.KRW)).thenAnswer(invocation -> {
            writer.executeWithoutResult(status -> collectDay(collect, soldDate, recollectedAt));
            return itemRepository.findPayoutDateCounts(List.of(soldDate), CurrencyCode.KRW);
        });
        var queryAdapter = new SettlementAdminQueryAdapter(dayRepository, interleavedItems, mismatchRepository);
        var processor = new SettlementAdminQueryProcessor(queryAdapter, Clock.fixed(recollectedAt, ZoneOffset.UTC));
        var facade = new SettlementAdminFacade(processor, mock(SettlementMismatchResolveProcessor.class),
            mock(SettlementAdminAuditProcessor.class), new SettlementAdminPresenter());
        ProxyFactory factory = new ProxyFactory(facade);
        factory.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
        var admin = (SettlementDayAdminUseCase) factory.getProxy();

        try {
            writer.executeWithoutResult(status -> collectDay(collect, soldDate, NOW));
            assertThat(admin.search(new SettlementDaySearchCommand(soldDate, soldDate))).singleElement().satisfies(day -> {
                assertThat(day.collectedAt()).isEqualTo(NOW);
                assertThat(day.payoutSchedule().dates()).containsExactly(paidOutDate);
                assertThat(day.payoutSchedule().observedAt()).isEqualTo(day.collectedAt());
            });
            assertThat(adminQueryPort.findDays(soldDate, soldDate, CurrencyCode.KRW))
                .extracting(SettlementDayAdminQueryResult::collectedAt, SettlementDayAdminQueryResult::payoutSchedule)
                .containsExactly(tuple(recollectedAt, new PayoutSchedule(List.of(newPaidOutDate), 0)));
        } finally {
            writer.executeWithoutResult(status -> {
                itemPort.replaceSoldDate(soldDate, List.of(), recollectedAt);
                em.getEntityManager().createQuery("delete from SettlementDayEntity d where d.soldDate = :soldDate and d.currency = :currency")
                    .setParameter("soldDate", soldDate)
                    .setParameter("currency", CurrencyCode.KRW)
                    .executeUpdate();
            });
        }
    }

    private static long collectDay(SettlementCollectProcessor collect, LocalDate soldDate, Instant at) {
        long runId = collect.claim(soldDate, at).runId();
        collect.recordCollection(soldDate, runId, collect.fetch(soldDate), at);
        return runId;
    }

    private static PgSettlementItem settlementItem(String transactionKey, String paymentKey, LocalDate date, long amount, long fee, long payout, CurrencyCode currency) {
        return settlementItem(transactionKey, paymentKey, date, null, amount, fee, payout, currency);
    }

    private static PgSettlementItem settlementItem(String transactionKey, String paymentKey, LocalDate soldDate, LocalDate paidOutDate,
        long amount, long fee, long payout, CurrencyCode currency) {
        return new PgSettlementItem(transactionKey, paymentKey, null, soldDate, paidOutDate, SettlementPaymentMethod.CARD, amount, fee, payout, currency,
            amount < 0, null);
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
        long fixtureId = 61L;
        transaction.executeWithoutResult(status -> dayPort.save(SettlementDay.claimed(fixtureId, SOLD_DATE, CurrencyCode.KRW, RUN, NOW)));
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
            transaction.executeWithoutResult(status -> em.getEntityManager()
                .createQuery("delete from SettlementDayEntity d where d.id = :id")
                .setParameter("id", fixtureId)
                .executeUpdate());
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("스냅숏 DDL 의 check — MANUAL 은 관리자 · 사유가 모두 있어야 하고 그 밖의 해소는 둘 다 없어야 하며, resolution 은 AUTO_CLEARED · MANUAL 만 받는다")
    void manualFieldsAndResolutionChecksHoldInDatabase() throws Exception {
        // 별도 연결(자동 커밋) — 거절된 문장은 아무것도 남기지 않고, 앞 문장의 실패가 뒤 문장의 트랜잭션을 중단시키지도 않는다
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            try {
                for (String[] invalid : new String[][] {{"'MANUAL'", "null", "'확인함'"}, {"'MANUAL'", "9001", "null"}, {"'AUTO_CLEARED'", "9001", "null"},
                    {"'AUTO_CLEARED'", "null", "'확인함'"}}) {
                    assertThatThrownBy(() -> statement.executeUpdate(insertResolvedMismatch(invalid[0], invalid[1], invalid[2])))
                        .as("%s", String.join(" / ", invalid)).hasMessageContaining("ck_settlement_mismatch_manual_fields");
                }
                assertThatThrownBy(() -> statement.executeUpdate(insertResolvedMismatch("'OTHER'", "null", "null"))).hasMessageContaining("violates check constraint");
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
