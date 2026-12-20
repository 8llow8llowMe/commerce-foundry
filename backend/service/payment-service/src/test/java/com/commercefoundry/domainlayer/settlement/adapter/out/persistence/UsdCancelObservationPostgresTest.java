package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import static com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status.PENDING;
import static com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status.SUCCEEDED;
import static com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution.AUTO_CLEARED;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.PaymentLedgerQueryAdapter;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.PaymentCancelEntity;
import com.commercefoundry.domainlayer.payment.application.mapper.PaymentMapper;
import com.commercefoundry.domainlayer.payment.application.mapper.PaymentMapperImpl;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentLedgerProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentGateway;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.presenter.SettlementAdminPresenter;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementPaymentFeeInternalResponse;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.presenter.SettlementPaymentFeeInternalPresenter;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.presenter.SettlementReconcileInternalPresenter;
import com.commercefoundry.domainlayer.settlement.adapter.out.client.pg.toss.TossSettlementGatewayAdapter;
import com.commercefoundry.domainlayer.settlement.adapter.out.client.pg.toss.TossSettlementsClient;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.custom.SettlementMismatchCustomRepositoryImpl;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementReconcileCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementDayAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementPaymentFeeInternalUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementReconcileInternalUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementDayRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementItemRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.service.SettlementAdminFacade;
import com.commercefoundry.domainlayer.settlement.application.service.SettlementPaymentFeeInternalFacade;
import com.commercefoundry.domainlayer.settlement.application.service.SettlementReconcileInternalFacade;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminAuditProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminQueryProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementCollectProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementMismatchResolveProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementPaymentFeeProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementReconcileProcessor;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCalendar;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCollectionSummary;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.global.config.PaymentServiceFeaturesConfig;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import com.commercefoundry.global.properties.TossPaymentsProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import feign.FeignException;
import feign.Request;
import feign.Response;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 합성 입력을 기존 정산 어댑터로 읽고, 실제 저장·대사와 결제별 수수료 조회 경계를 연결한다. */
@DataJpaTest(properties = {"payment.settlement.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=payment", "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnableConfigurationProperties(PaymentSettlementProperties.class)
@Import({PaymentServiceFeaturesConfig.class, PaymentMapperImpl.class, PaymentLedgerQueryAdapter.class, PaymentLedgerProcessor.class,
    SettlementItemRepositoryAdapter.class, SettlementDayRepositoryAdapter.class, SettlementMismatchRepositoryAdapter.class,
    SettlementCollectProcessor.class, SettlementReconcileProcessor.class, SettlementReconcileInternalPresenter.class, SettlementReconcileInternalFacade.class,
    SettlementPaymentFeeProcessor.class, SettlementPaymentFeeInternalPresenter.class, SettlementPaymentFeeInternalFacade.class,
    TossSettlementGatewayAdapter.class, SettlementPersistenceContract.Ids.class, UsdCancelObservationPostgresTest.SourceConfig.class,
    QuerydslConfigurer.class, SettlementMismatchCustomRepositoryImpl.class, SettlementAdminQueryAdapter.class, SettlementAdminQueryProcessor.class,
    SettlementAdminFacade.class, SettlementAdminPresenter.class, SettlementAdminAuditProcessor.class, SettlementMismatchResolveProcessor.class,
    SettlementMismatchResolutionRepositoryAdapter.class})
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(SettlementTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class UsdCancelObservationPostgresTest {

    private static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");
    private static final long USD_PAYMENT = 9_000_000_101L;
    private static final long USD_WITHOUT_ITEMS = USD_PAYMENT + 1;
    private static final long KRW_PAYMENT = USD_PAYMENT + 2;
    private static final long KRW_PG_ONLY_PAYMENT = USD_PAYMENT + 3;
    private static final String USD_KEY = "fixture-usd-payment";
    private static final String USD_WITHOUT_ITEMS_KEY = "fixture-usd-without-items";
    private static final String KRW_KEY = "fixture-krw-payment";
    private static final String KRW_PG_ONLY_KEY = "fixture-krw-pg-only";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = SettlementTestPostgres.instance();

    @MockitoBean TossSettlementsClient source;
    @MockitoBean Clock clock;
    @Autowired JsonMapper json;
    @Autowired EntityManager em;
    @Autowired PaymentMapper paymentMapper;
    @Autowired PaymentLedgerProcessor ledgerReader;
    @Autowired SettlementReconcileInternalUseCase reconciliation;
    @Autowired SettlementCollectProcessor collector;
    @Autowired SettlementDayAdminUseCase dayReader;
    @Autowired SettlementPaymentFeeInternalUseCase feeReader;
    @Autowired SettlementItemRepositoryPort items;
    @Autowired SettlementDayRepositoryPort days;
    @Autowired SettlementMismatchRepositoryPort mismatches;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired DataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeAll
    static void checkBeforeClass(@Autowired DataSource dataSource) {
        SettlementTestPostgres.assertEmpty(new JdbcTemplate(dataSource));
    }

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        when(clock.instant()).thenReturn(NOW);
    }

    @AfterEach
    void clean() {
        // Facade가 호출자 트랜잭션을 끊으므로 합성 매출일과 결제 ID의 커밋 행만 별도로 정리한다.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            for (String table : List.of("settlement_mismatch", "pg_settlement_item", "settlement_day")) {
                jdbc.update("delete from payment." + table + " where sold_date in (?, ?)", SOLD_DATE, SOLD_DATE.plusDays(1));
            }
            jdbc.update("delete from payment.payment_cancel where payment_id in (?, ?, ?, ?)",
                USD_PAYMENT, USD_WITHOUT_ITEMS, KRW_PAYMENT, KRW_PG_ONLY_PAYMENT);
            jdbc.update("delete from payment.payment where id in (?, ?, ?, ?)",
                USD_PAYMENT, USD_WITHOUT_ITEMS, KRW_PAYMENT, KRW_PG_ONLY_PAYMENT);
        });
        SettlementTestPostgres.assertEmpty(jdbc);
    }

    @Test
    void usdCancelReferencesAndRepeatedDeliveryKeepKnownFeesProvisional() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            savePayment(USD_PAYMENT, USD_KEY, Money.of(8_950, USD), PaymentStatus.PARTIAL_CANCELED);
            savePayment(USD_WITHOUT_ITEMS, USD_WITHOUT_ITEMS_KEY, Money.of(5_000, USD), PaymentStatus.DONE);
            em.persist(PaymentCancelEntity.from(new PaymentCancel(901, USD_PAYMENT, Money.of(321, USD), SUCCEEDED)));
            em.persist(PaymentCancelEntity.from(new PaymentCancel(902, USD_PAYMENT, Money.of(45, USD), SUCCEEDED)));
            em.persist(PaymentCancelEntity.from(new PaymentCancel(903, USD_PAYMENT, Money.of(71, USD), PENDING)));
        });
        var originalLedger = ledgerReader.findByPaymentIds(List.of(USD_PAYMENT));
        assertThat(originalLedger).singleElement().satisfies(entry -> {
            assertThat(entry.pgCancelPending()).isTrue();
            assertThat(entry.cancelLedger().pgCanceled()).isEqualTo(Money.of(366, USD));
        });
        assertFees("UNAVAILABLE", null);

        var approval = row("usd-approval", USD_KEY, USD, "89.50", "0.51", false);
        var first = row("usd-partial-a", USD_KEY, USD, "3.21", "-0.02", true);
        var second = row("usd-partial-b", USD_KEY, USD, "-0.45", "-0.01", true);
        var replayed = payload(approval, first, second, first);
        when(source.getSettlements(anyString(), eq(SOLD_DATE), eq(SOLD_DATE), eq("soldDate"), eq(1), anyInt()))
            .thenReturn(replayed, replayed, payload(approval, first, row("usd-partial-b", USD_KEY, USD, "-0.46", "-0.01", true)));

        assertThat(reconciliation.reconcile(new SettlementReconcileCommand(SOLD_DATE)).newMismatchCount()).isZero();
        assertThat(items.findByPaymentKeys(List.of(USD_KEY))).extracting(PgSettlementItem::transactionKey, PgSettlementItem::amount, PgSettlementItem::currency)
            .containsExactlyInAnyOrder(tuple("usd-approval", 8_950L, USD), tuple("usd-partial-a", -321L, USD), tuple("usd-partial-b", -45L, USD));
        assertFees("PROVISIONAL", new MoneyItem(48, "USD"));
        var firstCollection = storedItems();

        when(clock.instant()).thenReturn(NOW.plusSeconds(10));
        assertThat(reconciliation.reconcile(new SettlementReconcileCommand(SOLD_DATE)).staleDeletedCount()).isZero();
        assertThat(storedItems()).isEqualTo(firstCollection);
        assertFees("PROVISIONAL", new MoneyItem(48, "USD"));

        when(clock.instant()).thenReturn(NOW.plusSeconds(20));
        assertThat(reconciliation.reconcile(new SettlementReconcileCommand(SOLD_DATE)).newMismatchCount()).isZero();
        assertThat(items.findByPaymentKeys(List.of(USD_KEY))).filteredOn(PgSettlementItem::canceled)
            .extracting(PgSettlementItem::transactionKey, PgSettlementItem::amount)
            .containsExactlyInAnyOrder(tuple("usd-partial-a", -321L), tuple("usd-partial-b", -46L));
        var updated = storedItems();
        assertThat(updated.get("usd-partial-a")).isEqualTo(firstCollection.get("usd-partial-a"));
        assertThat(updated.get("usd-partial-b").get("id")).isEqualTo(firstCollection.get("usd-partial-b").get("id"));
        assertThat(mismatches.findByPaymentKeys(List.of(USD_KEY, USD_WITHOUT_ITEMS_KEY))).isEmpty();
        assertFees("PROVISIONAL", new MoneyItem(48, "USD"));
        assertThat(ledgerReader.findByPaymentIds(List.of(USD_PAYMENT))).isEqualTo(originalLedger);
    }

    @Test
    void missingRequiredUsdAmountFailsCollectionAndLeavesExistingAmountMismatchIntact() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            savePayment(USD_PAYMENT, USD_KEY, Money.of(8_950, USD), PaymentStatus.DONE);
            savePayment(KRW_PAYMENT, KRW_KEY, Money.of(12_300, KRW), PaymentStatus.DONE);
        });
        var krwApproval = row("krw-approval", KRW_KEY, KRW, "12301", "100", false);
        var usdCancel = row("usd-cancel", USD_KEY, USD, "-3.21", "-0.02", true);
        var incomplete = usdCancel.deepCopy();
        incomplete.remove("amount");
        var complete = payload(krwApproval, usdCancel);
        when(source.getSettlements(anyString(), eq(SOLD_DATE), eq(SOLD_DATE), eq("soldDate"), eq(1), anyInt()))
            .thenReturn(complete, payload(row("krw-approval", KRW_KEY, KRW, "12300", "100", false), incomplete), complete);
        var command = new SettlementReconcileCommand(SOLD_DATE);

        assertThat(reconciliation.reconcile(command).newMismatchCount()).isEqualTo(1);
        var stored = storedItems();
        var previousFee = feeReader.getPaymentFees(List.of(USD_PAYMENT));
        assertThat(previousFee.items()).singleElement().satisfies(item -> {
            assertThat(item.feeStatus().code()).isEqualTo("PROVISIONAL");
            assertThat(item.feeAmount()).isEqualTo(new MoneyItem(-2, "USD"));
        });
        var originalMismatches = mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY));
        assertThat(originalMismatches).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.type()).isEqualTo(SettlementMismatchType.AMOUNT);
            assertThat(mismatch.status()).isEqualTo(SettlementMismatchStatus.OPEN);
            assertThat(mismatch.currency()).isEqualTo(KRW);
            assertThat(mismatch.expectedAmount()).isEqualTo(12_300);
            assertThat(mismatch.actualAmount()).isEqualTo(12_301);
        });

        when(clock.instant()).thenReturn(NOW.plusSeconds(10));
        assertThatThrownBy(() -> reconciliation.reconcile(command)).isInstanceOfSatisfying(SettlementException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(SettlementErrorCode.PG_COLLECTION_FAILED));
        assertThat(days.findBySoldDates(List.of(SOLD_DATE), KRW)).singleElement()
            .satisfies(day -> assertThat(day.status()).isEqualTo(SettlementDayStatus.FAILED));
        assertThat(storedItems()).isEqualTo(stored);
        assertThat(mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY))).containsExactlyElementsOf(originalMismatches);
        assertThat(feeReader.getPaymentFees(List.of(USD_PAYMENT))).isEqualTo(previousFee);

        when(clock.instant()).thenReturn(NOW.plusSeconds(20));
        var retried = reconciliation.reconcile(command);
        assertThat(retried.newMismatchCount()).isZero();
        assertThat(retried.autoClearedCount()).isZero();
        assertThat(retried.mismatchCount()).isEqualTo(1);
        assertThat(retried.status().code()).isEqualTo("RECONCILED");
        var original = originalMismatches.getFirst();
        assertThat(mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY))).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.id()).isEqualTo(original.id());
            assertThat(mismatch.type()).isEqualTo(original.type());
            assertThat(mismatch.status()).isEqualTo(original.status());
            assertThat(mismatch.currency()).isEqualTo(original.currency());
            assertThat(mismatch.expectedAmount()).isEqualTo(original.expectedAmount());
            assertThat(mismatch.actualAmount()).isEqualTo(original.actualAmount());
        });
        assertThat(storedItems()).isEqualTo(stored);
    }

    @Test
    void exactUsdFullCancelAndSoldDateReplacementKeepKrwReconciliationIsolated() {
        long usdApprovalCents = 9_007_199_254_740_991L;
        long usdRemainderCents = usdApprovalCents - 1;
        var paymentIds = List.of(USD_PAYMENT, USD_WITHOUT_ITEMS, KRW_PAYMENT);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            savePayment(USD_PAYMENT, USD_KEY, Money.of(usdApprovalCents, USD), PaymentStatus.CANCELED);
            savePayment(USD_WITHOUT_ITEMS, USD_WITHOUT_ITEMS_KEY, Money.of(5_000, USD), PaymentStatus.DONE);
            savePayment(KRW_PAYMENT, KRW_KEY, Money.of(12_300, KRW), PaymentStatus.DONE);
            em.persist(PaymentCancelEntity.from(new PaymentCancel(904, USD_PAYMENT, Money.of(1, USD), SUCCEEDED)));
            em.persist(PaymentCancelEntity.from(new PaymentCancel(905, USD_PAYMENT, Money.of(usdRemainderCents, USD), SUCCEEDED)));
        });
        var originalLedger = ledgerReader.findByPaymentIds(paymentIds);
        var usdLedger = originalLedger.stream().filter(entry -> entry.payment().id() == USD_PAYMENT).findFirst().orElseThrow();
        assertThat(usdLedger.payment().amount()).isEqualTo(Money.of(usdApprovalCents, USD));
        assertThat(usdLedger.cancelLedger().pgCanceled()).isEqualTo(Money.of(usdApprovalCents, USD));
        assertThat(usdLedger.pgCancelPending()).isFalse();
        var originalUsdCancels = storedUsdCancels();
        assertThat(originalUsdCancels).containsExactly(
            Map.of("claim_id", 904L, "amount", 1L, "currency", "USD", "status", "SUCCEEDED"),
            Map.of("claim_id", 905L, "amount", usdRemainderCents, "currency", "USD", "status", "SUCCEEDED"));

        var usdApproval = row("usd-full-approval", USD_KEY, USD, "90071992547409.91", "0.05", false);
        var usdPartial = row("usd-cent-cancel", USD_KEY, USD, "0.01", "-0.01", true);
        var usdStale = row("usd-stale-cancel", USD_KEY, USD, "-0.02", "-0.02", true);
        var usdRemainder = row("usd-remainder-cancel", USD_KEY, USD, "-90071992547409.90", "-0.04", true);
        var krwPgOnly = row("krw-pg-only", KRW_PG_ONLY_KEY, KRW, "7700", "100", false).put("payOutAmount", 7_600);
        var krwLedgerOnly = row("krw-ledger-only", KRW_KEY, KRW, "12300", "200", false).put("payOutAmount", 12_100);

        // 같은 매출일의 두 합성 응답을 수집한다. 둘째 응답에는 기존 2센트 거래 대신 잔여 취소가 있다.
        var original = payload(usdApproval, usdPartial, usdStale, krwPgOnly);
        var corrected = payload(usdApproval, usdPartial, usdRemainder, krwPgOnly, krwLedgerOnly);
        when(source.getSettlements(anyString(), eq(SOLD_DATE), eq(SOLD_DATE), eq("soldDate"), eq(1), anyInt()))
            .thenReturn(original, corrected, corrected);
        var command = new SettlementReconcileCommand(SOLD_DATE);
        var paymentKeys = List.of(KRW_KEY, KRW_PG_ONLY_KEY, USD_KEY);

        var first = reconciliation.reconcile(command);
        assertThat(first.newMismatchCount()).isEqualTo(2);
        assertThat(first.mismatchCount()).isEqualTo(2);
        assertThat(first.staleDeletedCount()).isZero();
        assertThat(first.pgAmountTotal()).isEqualTo(new MoneyItem(7_700, "KRW"));
        assertKrwSummary(1, 7_700, 100, 7_600, 2);
        var storedBefore = storedItems();
        assertThat(storedBefore).containsOnlyKeys("usd-full-approval", "usd-cent-cancel", "usd-stale-cancel", "krw-pg-only");
        assertThat(storedBefore.get("usd-stale-cancel")).containsEntry("amount", -2L).containsEntry("currency", "USD");
        var opened = mismatches.findByPaymentKeys(paymentKeys);
        assertThat(opened).extracting(SettlementMismatch::paymentKey, SettlementMismatch::type, SettlementMismatch::status,
                SettlementMismatch::expectedAmount, SettlementMismatch::actualAmount, SettlementMismatch::currency)
            .containsExactlyInAnyOrder(
                tuple(KRW_KEY, SettlementMismatchType.MISSING_IN_PG, SettlementMismatchStatus.OPEN, 12_300L, 0L, KRW),
                tuple(KRW_PG_ONLY_KEY, SettlementMismatchType.MISSING_IN_LEDGER, SettlementMismatchStatus.OPEN, 0L, 7_700L, KRW));
        assertFees("PROVISIONAL", new MoneyItem(2, "USD"));
        assertThat(ledgerReader.findByPaymentIds(paymentIds)).containsExactlyInAnyOrderElementsOf(originalLedger);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            savePayment(KRW_PG_ONLY_PAYMENT, KRW_PG_ONLY_KEY, Money.of(7_700, KRW), PaymentStatus.DONE));
        when(clock.instant()).thenReturn(NOW.plusSeconds(10));
        var repaired = reconciliation.reconcile(command);
        assertThat(repaired.newMismatchCount()).isZero();
        assertThat(repaired.autoClearedCount()).isEqualTo(2);
        assertThat(repaired.mismatchCount()).isZero();
        assertThat(repaired.staleDeletedCount()).isEqualTo(1);
        assertThat(repaired.pgAmountTotal()).isEqualTo(new MoneyItem(20_000, "KRW"));
        assertKrwSummary(2, 20_000, 300, 19_700, 0);

        var usdItems = items.findByPaymentKeys(List.of(USD_KEY));
        assertThat(usdItems).extracting(PgSettlementItem::transactionKey, PgSettlementItem::amount, PgSettlementItem::currency, PgSettlementItem::canceled)
            .containsExactlyInAnyOrder(
                tuple("usd-full-approval", usdApprovalCents, USD, false),
                tuple("usd-cent-cancel", -1L, USD, true),
                tuple("usd-remainder-cancel", -usdRemainderCents, USD, true));
        assertThat(usdItems.stream().mapToLong(PgSettlementItem::approvedAmount).sum()).isEqualTo(usdLedger.payment().amount().amount());
        assertThat(usdItems.stream().mapToLong(PgSettlementItem::canceledAmount).sum()).isEqualTo(usdLedger.cancelLedger().pgCanceled().amount());
        assertFeesAfterKrwReconciliation();

        var storedAfter = storedItems();
        assertThat(storedAfter).doesNotContainKey("usd-stale-cancel");
        assertThat(storedAfter.get("usd-full-approval")).isEqualTo(storedBefore.get("usd-full-approval"));
        assertThat(storedAfter.get("usd-cent-cancel")).isEqualTo(storedBefore.get("usd-cent-cancel"));
        assertThat(storedAfter.get("krw-pg-only")).isEqualTo(storedBefore.get("krw-pg-only"));
        var resolved = mismatches.findByPaymentKeys(paymentKeys);
        assertThat(resolved).extracting(SettlementMismatch::id, SettlementMismatch::paymentKey, SettlementMismatch::type, SettlementMismatch::status,
                SettlementMismatch::resolution, SettlementMismatch::currency)
            .containsExactlyInAnyOrderElementsOf(opened.stream()
                .map(mismatch -> tuple(mismatch.id(), mismatch.paymentKey(), mismatch.type(), SettlementMismatchStatus.RESOLVED, AUTO_CLEARED, KRW))
                .toList());

        when(clock.instant()).thenReturn(NOW.plusSeconds(20));
        var replayed = reconciliation.reconcile(command);
        assertThat(replayed.newMismatchCount()).isZero();
        assertThat(replayed.autoClearedCount()).isZero();
        assertThat(replayed.mismatchCount()).isZero();
        assertThat(replayed.staleDeletedCount()).isZero();
        assertKrwSummary(2, 20_000, 300, 19_700, 0);
        assertThat(storedItems()).isEqualTo(storedAfter);
        assertThat(mismatches.findByPaymentKeys(paymentKeys)).containsExactlyInAnyOrderElementsOf(resolved);
        assertFeesAfterKrwReconciliation();
        assertThat(ledgerReader.findByPaymentIds(paymentIds)).containsExactlyInAnyOrderElementsOf(originalLedger);
        assertThat(storedUsdCancels()).isEqualTo(originalUsdCancels);
    }

    @Test
    void correctedLaterSoldDateCommitsOnlyCompleteSourceAndKeepsCurrencyStatesIndependent() {
        LocalDate cancelDate = SOLD_DATE.plusDays(1);
        Instant cancelRecordedAt = SettlementCalendar.startOf(cancelDate);
        SettlementDay usdState = new TransactionTemplate(transactionManager).execute(status -> {
            savePayment(KRW_PAYMENT, KRW_KEY, Money.of(12_300, KRW), PaymentStatus.PARTIAL_CANCELED);
            savePayment(USD_PAYMENT, USD_KEY, Money.of(10_000, USD), PaymentStatus.PARTIAL_CANCELED);
            em.persist(PaymentCancelEntity.from(new PaymentCancel(906, KRW_PAYMENT, Money.of(1_200, KRW), SUCCEEDED)));
            em.persist(PaymentCancelEntity.from(new PaymentCancel(907, USD_PAYMENT, Money.of(1_200, USD), SUCCEEDED)));
            // 취소가 원장에 먼저 기록됐고 실행 시에는 3일 유예가 지난 상태다.
            em.flush();
            Timestamp ledgerTimestamp = Timestamp.from(cancelRecordedAt);
            jdbc.update("update payment.payment_cancel set created_at = ?, updated_at = ? where claim_id in (?, ?)", ledgerTimestamp, ledgerTimestamp, 906L, 907L);
            // 같은 날짜의 별도 통화 상태를 저장소에 합성한다. 기존 대사 진입점은 KRW만 실행한다.
            long runId = 9_100_000_001L;
            var independent = SettlementDay.claimed(9_100_000_002L, cancelDate, USD, runId, NOW.minusSeconds(60));
            return days.save(independent.collected(runId, new SettlementCollectionSummary(1, -1_200, -4, -1_196, USD), NOW.minusSeconds(50))
                .fail(runId));
        });
        var initialLedger = ledgerReader.findByPaymentIds(List.of(KRW_PAYMENT, USD_PAYMENT));
        when(source.getSettlements(anyString(), eq(SOLD_DATE), eq(SOLD_DATE), eq("soldDate"), eq(1), anyInt())).thenReturn(payload(
            row("earlier-krw-approval", KRW_KEY, KRW, "12300", "200", false),
            row("earlier-usd-approval", USD_KEY, USD, "100.00", "0.50", false)));

        assertThat(reconciliation.reconcile(new SettlementReconcileCommand(SOLD_DATE)).newMismatchCount()).isEqualTo(1);
        var opened = mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY)).getFirst();
        assertThat(opened).extracting(SettlementMismatch::soldDate, SettlementMismatch::type, SettlementMismatch::status,
            SettlementMismatch::expectedAmount, SettlementMismatch::actualAmount, SettlementMismatch::currency)
            .containsExactly(SOLD_DATE, SettlementMismatchType.CANCEL_TOTAL, SettlementMismatchStatus.OPEN, 1_200L, 0L, KRW);
        var approvalDay = days.findBySoldDates(List.of(SOLD_DATE), KRW);

        var usdCancel = row("later-usd-cancel", USD_KEY, USD, "-12.00", "-0.04", true).put("soldDate", cancelDate.toString())
            .put("approvedAt", "2026-11-20T00:00:01+09:00").put("payOutAmount", new BigDecimal("-11.96"));
        var updatedUsdCancel = usdCancel.deepCopy().put("paidOutDate", cancelDate.plusDays(4).toString());
        var krwCancel = row("later-krw-cancel", KRW_KEY, KRW, "-1200", "0", true).put("soldDate", cancelDate.toString());
        // 첫 페이지는 원천의 페이지 크기를 채우되 모두 같은 거래를 전달한다.
        byte[] fullPage = payload(Collections.nCopies(5_000, updatedUsdCancel).toArray(ObjectNode[]::new));
        byte[] conflictingPage = payload(krwCancel, updatedUsdCancel.deepCopy().put("paidOutDate", cancelDate.plusDays(5).toString()));
        byte[] correctedPage = payload(krwCancel, updatedUsdCancel);
        when(source.getSettlements(anyString(), eq(cancelDate), eq(cancelDate), eq("soldDate"), eq(1), anyInt()))
            .thenReturn(payload(usdCancel), fullPage, fullPage, fullPage);
        when(source.getSettlements(anyString(), eq(cancelDate), eq(cancelDate), eq("soldDate"), eq(2), anyInt()))
            .thenReturn(conflictingPage, correctedPage, correctedPage);
        var command = new SettlementReconcileCommand(cancelDate);

        assertThat(reconciliation.reconcile(command).newMismatchCount()).isZero();
        var before = storedItems();
        var previous = days.findBySoldDates(List.of(cancelDate), KRW).getFirst();
        assertThat(before.get("later-usd-cancel")).containsEntry("amount", -1_200L).containsEntry("currency", "USD").containsEntry("paid_out_date", null);
        assertThat(mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY))).containsExactly(opened);

        when(clock.instant()).thenReturn(NOW.plusSeconds(10));
        assertThatThrownBy(() -> reconciliation.reconcile(command)).isInstanceOfSatisfying(SettlementException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(SettlementErrorCode.PG_COLLECTION_FAILED));
        assertThat(storedItems()).isEqualTo(before);
        assertThat(days.findBySoldDates(List.of(cancelDate), KRW)).singleElement()
            .extracting(SettlementDay::id, SettlementDay::status, SettlementDay::collectedAt, SettlementDay::reconciledAt)
            .containsExactly(previous.id(), SettlementDayStatus.FAILED, previous.collectedAt(), previous.reconciledAt());
        assertThat(days.findBySoldDates(List.of(cancelDate), USD)).containsExactly(usdState);
        assertThat(mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY))).containsExactly(opened);

        Instant correctedAt = NOW.plusSeconds(20);
        when(clock.instant()).thenReturn(correctedAt);
        var corrected = reconciliation.reconcile(command);
        assertThat(corrected.itemCount()).isEqualTo(1);
        assertThat(corrected.newMismatchCount()).isZero();
        assertThat(corrected.autoClearedCount()).isEqualTo(1);
        var stored = storedItems();
        assertThat(stored).containsOnlyKeys("earlier-krw-approval", "earlier-usd-approval", "later-usd-cancel", "later-krw-cancel");
        assertThat(stored.get("earlier-krw-approval")).isEqualTo(before.get("earlier-krw-approval"));
        assertThat(stored.get("earlier-usd-approval")).isEqualTo(before.get("earlier-usd-approval"));
        assertThat(stored.get("later-usd-cancel")).containsEntry("id", before.get("later-usd-cancel").get("id"))
            .containsEntry("collected_at", Timestamp.from(correctedAt));
        assertThat(items.findByPaymentKeys(List.of(USD_KEY))).filteredOn(PgSettlementItem::canceled)
            .extracting(PgSettlementItem::soldDate, PgSettlementItem::approvedAt, PgSettlementItem::paidOutDate)
            .containsExactly(tuple(cancelDate, SettlementCalendar.startOf(SOLD_DATE).plusSeconds(1), cancelDate.plusDays(4)));
        assertThat(mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY))).singleElement()
            .extracting(SettlementMismatch::id, SettlementMismatch::soldDate, SettlementMismatch::status, SettlementMismatch::resolution,
                SettlementMismatch::resolvedAt)
            .containsExactly(opened.id(), SOLD_DATE, SettlementMismatchStatus.RESOLVED, AUTO_CLEARED, correctedAt);
        var resolved = mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY));

        when(clock.instant()).thenReturn(NOW.plusSeconds(30));
        var replay = reconciliation.reconcile(command);
        assertThat(replay.newMismatchCount()).isZero();
        assertThat(replay.autoClearedCount()).isZero();
        assertThat(replay.staleDeletedCount()).isZero();
        assertThat(storedItems()).isEqualTo(stored);
        assertThat(mismatches.findByPaymentKeys(List.of(KRW_KEY, USD_KEY))).isEqualTo(resolved);
        assertThat(days.findBySoldDates(List.of(SOLD_DATE), KRW)).isEqualTo(approvalDay);
        assertThat(days.findBySoldDates(List.of(cancelDate), USD)).containsExactly(usdState);
        assertThat(days.findBySoldDates(List.of(cancelDate), KRW)).singleElement()
            .extracting(SettlementDay::id, SettlementDay::status, SettlementDay::itemCount, SettlementDay::mismatchCount)
            .containsExactly(previous.id(), SettlementDayStatus.RECONCILED, 1, 0);
        assertThat(ledgerReader.findByPaymentIds(List.of(KRW_PAYMENT, USD_PAYMENT))).containsExactlyInAnyOrderElementsOf(initialLedger);
    }

    @Test
    void periodReadDistinguishesFreshCollectionFromPriorReconciliationAndSourceFailure() {
        LocalDate usdOnlyDay = SOLD_DATE.plusDays(1);
        LocalDate untouchedDay = usdOnlyDay.plusDays(1);
        LocalDate earlierPayout = SOLD_DATE.plusDays(5);
        LocalDate observedPayout = earlierPayout.plusDays(1);
        Instant reconciledAt = NOW.minusSeconds(60);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            savePayment(KRW_PAYMENT, KRW_KEY, Money.of(12_300, KRW), PaymentStatus.DONE);
            savePayment(USD_PAYMENT, USD_KEY, Money.of(10_000, USD), PaymentStatus.DONE);
        });

        var krwApproval = row("read-krw-approval", KRW_KEY, KRW, "12300", "200", false).put("paidOutDate", earlierPayout.toString());
        var usdApproval = row("read-usd-approval", USD_KEY, USD, "100.00", "0.50", false).put("paidOutDate", earlierPayout.plusDays(2).toString());
        var refreshedKrw = krwApproval.deepCopy().put("paidOutDate", observedPayout.toString());
        var usdOnly = row("read-usd-only", "fixture-usd-only-date", USD, "20.00", "0.12", false).put("soldDate", usdOnlyDay.toString());
        var request = Request.create(Request.HttpMethod.GET, "http://127.0.0.1:9/v1/settlements", Map.of(), null, StandardCharsets.UTF_8, null);
        var sourceFailure = FeignException.errorStatus("fixture", Response.builder().status(503).reason("Synthetic source unavailable").request(request).build());
        when(source.getSettlements(anyString(), eq(SOLD_DATE), eq(SOLD_DATE), eq("soldDate"), eq(1), anyInt()))
            .thenReturn(payload(krwApproval, usdApproval), payload(refreshedKrw, usdApproval)).thenThrow(sourceFailure);
        when(source.getSettlements(anyString(), eq(usdOnlyDay), eq(usdOnlyDay), eq("soldDate"), eq(1), anyInt())).thenReturn(payload(usdOnly));

        var historicPeriod = new SettlementDaySearchCommand(SOLD_DATE, SOLD_DATE);
        var requestPeriod = new SettlementDaySearchCommand(SOLD_DATE, untouchedDay);
        var command = new SettlementReconcileCommand(SOLD_DATE);
        when(clock.instant()).thenReturn(reconciledAt);
        assertThat(reconciliation.reconcile(command).status().code()).isEqualTo("RECONCILED");
        assertThat(dayReader.search(historicPeriod)).singleElement().satisfies(day -> {
            assertThat(day.status().code()).isEqualTo("RECONCILED");
            assertThat(day.collectedAt()).isEqualTo(reconciledAt);
            assertThat(day.reconciledAt()).isEqualTo(reconciledAt);
            assertThat(day.payoutSchedule().dates()).containsExactly(earlierPayout);
        });
        assertThat(dayReader.search(new SettlementDaySearchCommand(usdOnlyDay, untouchedDay))).isEmpty();
        assertPeriodFeeStatuses("CONFIRMED");

        when(clock.instant()).thenReturn(NOW);
        // 운영 파이프라인의 수집 커밋과 대사 커밋 사이를 읽는다.
        collectForRead(SOLD_DATE);
        collectForRead(usdOnlyDay);
        var summaries = dayReader.search(requestPeriod);
        assertThat(summaries).extracting(SettlementDayAdminItem::soldDate).containsExactly(usdOnlyDay, SOLD_DATE);
        var emptyKrw = summaries.getFirst();
        assertThat(emptyKrw.status().code()).isEqualTo("COLLECTED");
        assertThat(emptyKrw.itemCount()).isZero();
        assertThat(emptyKrw.collectedAt()).isEqualTo(NOW);
        assertThat(emptyKrw.reconciledAt()).isNull();
        assertThat(emptyKrw.payoutSchedule()).isEqualTo(new SettlementDayAdminItem.PayoutSchedule(List.of(), 0, "TOSS_SETTLEMENT", NOW));
        assertThat(items.findByPaymentKeys(List.of(usdOnly.get("paymentKey").stringValue()))).singleElement()
            .extracting(PgSettlementItem::currency).isEqualTo(USD);
        var collected = summaries.getLast();
        assertThat(collected.status().code()).isEqualTo("COLLECTED");
        assertThat(collected.collectedAt()).isEqualTo(NOW);
        assertThat(collected.reconciledAt()).isEqualTo(reconciledAt);
        assertThat(collected.payoutSchedule()).isEqualTo(new SettlementDayAdminItem.PayoutSchedule(List.of(observedPayout), 0, "TOSS_SETTLEMENT", NOW));
        assertPeriodFeeStatuses("PROVISIONAL");

        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        assertThatThrownBy(() -> reconciliation.reconcile(command)).isInstanceOfSatisfying(SettlementException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(SettlementErrorCode.PG_COLLECTION_FAILED));
        var afterFailure = dayReader.search(requestPeriod);
        assertThat(afterFailure).hasSize(2);
        assertThat(afterFailure.getFirst()).isEqualTo(emptyKrw);
        var failed = afterFailure.getLast();
        assertThat(failed.status().code()).isEqualTo("FAILED");
        assertThat(failed).usingRecursiveComparison().ignoringFields("status").isEqualTo(collected);
        assertThat(dayReader.search(new SettlementDaySearchCommand(untouchedDay, untouchedDay))).isEmpty();
        assertPeriodFeeStatuses("PROVISIONAL");
        verify(source, times(3)).getSettlements(anyString(), eq(SOLD_DATE), eq(SOLD_DATE), eq("soldDate"), eq(1), anyInt());
        verify(source).getSettlements(anyString(), eq(usdOnlyDay), eq(usdOnlyDay), eq("soldDate"), eq(1), anyInt());
        verifyNoMoreInteractions(source);
    }

    private void collectForRead(LocalDate soldDate) {
        long runId = collector.claim(soldDate, NOW).runId();
        collector.recordCollection(soldDate, runId, collector.fetch(soldDate), NOW);
    }

    private void assertPeriodFeeStatuses(String krwStatus) {
        var fees = feeReader.getPaymentFees(List.of(KRW_PAYMENT, USD_PAYMENT));
        assertThat(fees.items()).extracting(SettlementPaymentFeeInternalResponse.Item::paymentId, item -> item.feeStatus().code())
            .containsExactly(tuple(Long.toString(KRW_PAYMENT), krwStatus), tuple(Long.toString(USD_PAYMENT), "PROVISIONAL"));
    }

    private void assertKrwSummary(int itemCount, long pgAmount, long fee, long payOut, int mismatches) {
        assertThat(days.findBySoldDates(List.of(SOLD_DATE), KRW)).extracting(SettlementDay::itemCount, SettlementDay::pgAmountTotal,
                SettlementDay::feeTotal, SettlementDay::payOutTotal, SettlementDay::mismatchCount, SettlementDay::status)
            .containsExactly(tuple(itemCount, pgAmount, fee, payOut, mismatches, SettlementDayStatus.RECONCILED));
        assertThat(days.findBySoldDates(List.of(SOLD_DATE), USD)).isEmpty();
    }

    private void assertFeesAfterKrwReconciliation() {
        // 같은 매출일의 KRW 거래를 함께 조회해 RECONCILED 상태가 이 수수료 판정에 쓰이게 한다.
        var result = feeReader.getPaymentFees(List.of(KRW_PAYMENT, USD_PAYMENT, USD_WITHOUT_ITEMS));
        assertThat(result.settlementEnabled()).isTrue();
        assertThat(result.items()).extracting(SettlementPaymentFeeInternalResponse.Item::paymentId, item -> item.feeStatus().code(),
            SettlementPaymentFeeInternalResponse.Item::feeAmount).containsExactly(
                tuple(Long.toString(KRW_PAYMENT), "CONFIRMED", new MoneyItem(200, "KRW")),
                tuple(Long.toString(USD_PAYMENT), "PROVISIONAL", new MoneyItem(0, "USD")),
                tuple(Long.toString(USD_WITHOUT_ITEMS), "UNAVAILABLE", null));
    }

    private void assertFees(String usdStatus, MoneyItem usdFee) {
        var result = feeReader.getPaymentFees(List.of(USD_WITHOUT_ITEMS, USD_PAYMENT, USD_PAYMENT));
        assertThat(result.settlementEnabled()).isTrue();
        assertThat(result.items()).extracting(SettlementPaymentFeeInternalResponse.Item::paymentId, item -> item.feeStatus().code(),
            SettlementPaymentFeeInternalResponse.Item::feeAmount).containsExactly(
                tuple(Long.toString(USD_WITHOUT_ITEMS), "UNAVAILABLE", null), tuple(Long.toString(USD_PAYMENT), usdStatus, usdFee));
    }

    private void savePayment(long id, String key, Money amount, PaymentStatus status) {
        Instant approvedAt = SettlementCalendar.startOf(SOLD_DATE).plusSeconds(1);
        // 신규 승인 게이트를 통과하지 않고 이미 저장된 승인·부분취소 행의 모양만 만든다.
        Payment payment = new Payment(id, id + 1_000, 7_000_000_001L, Long.toString(id), PaymentGateway.TOSS, amount, "합성 결제", status,
            key, PaymentMethod.CARD, null, "DONE", approvedAt.minusSeconds(1), approvedAt, null, null, null,
            false, null, null, new UUID(0, id).toString(), null, null);
        em.persist(paymentMapper.toEntity(payment));
    }

    private List<Map<String, Object>> storedUsdCancels() {
        return jdbc.queryForList("select claim_id, amount, currency, status from payment.payment_cancel where payment_id = ? order by claim_id", USD_PAYMENT);
    }

    private Map<String, Map<String, Object>> storedItems() {
        return jdbc.queryForList("select * from payment.pg_settlement_item").stream()
            .collect(Collectors.toMap(row -> (String) row.get("transaction_key"), Function.identity()));
    }

    private ObjectNode row(String transactionKey, String paymentKey, CurrencyCode currency, String amount, String fee, boolean canceled) {
        ObjectNode row = json.createObjectNode().put("transactionKey", transactionKey).put("paymentKey", paymentKey)
            .put("soldDate", SOLD_DATE.toString()).put("currency", currency.name()).put("amount", new BigDecimal(amount));
        row.putArray("fees").addObject().put("supplyAmount", new BigDecimal(fee));
        if (canceled) {
            row.putObject("cancel");
        }
        return row;
    }

    private byte[] payload(ObjectNode... rows) {
        return json.writeValueAsBytes(json.createArrayNode().addAll(List.of(rows)));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SourceConfig {
        @Bean JsonMapper settlementJsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean TossPaymentsProperties syntheticSourceProperties() {
            return new TossPaymentsProperties("fixture-only", "http://127.0.0.1:9");
        }
    }
}
