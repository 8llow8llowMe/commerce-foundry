package com.commercefoundry.domainlayer.aiusage.application.service;

import static com.commercefoundry.ai.support.StubMessagesServer.ok;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiRequest;
import com.commercefoundry.ai.support.StubMessagesServer;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageInternalReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageSettleCommand;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiBudgetExceededException;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiDailyBudgetExceededException;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageOperationConflictException;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageOperationReservation;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageInternalUseCase;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageMaintenanceUseCase;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageMeterUseCase;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageReservationOperationUseCase;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.AiBudgetProcessor;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.AiUsageMeterProcessor;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageOperationDecision;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCall;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageStatus;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 합성 PostgreSQL과 루프백 공급자 스텁으로 예약·정산과 전송 경계를 검증한다. */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "ai.enabled=true",
    "ai.provider=anthropic",
    "ai.api-key=stub-key",
    "ai.allow-insecure-loopback=true",
    "ai.default-model=test-small",
    "ai.default-max-tokens=1000",
    "ai.read-timeout=15s",
    "ai.request-timeout=20s",
    "ai.max-retries=0",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.lease-sweep.initial-delay=PT1H",
    "operations.ai.budget.monthly-usd=0.03",
    "operations.ai.budget.zone=UTC",
    "operations.ai.budget.daily-limits.support-faq.usd=0.012",
    "operations.ai.budget.daily-limits.support-faq.effective-from=2026-11-30",
    "operations.ai.budget.daily-limits.support-summary.usd=0.006",
    "operations.ai.budget.daily-limits.support-summary.effective-from=2026-11-30",
    "operations.ai.budget.daily-limits.support-zero.usd=0",
    "operations.ai.budget.daily-limits.support-zero.effective-from=2026-11-30",
    "operations.ai.internal.allowed-features.support-service[0]=support-zero",
    "operations.ai.pricing.models.test-free.input=0",
    "operations.ai.pricing.models.test-free.output=0",
    "operations.ai.pricing.models.test-free.cache-write=0",
    "operations.ai.pricing.models.test-free.cache-read=0",
    "operations.ai.reservation-sweep.initial-delay=PT1H",
    "operations.ai.retention.initial-delay=PT1H"
})
class AiUsageDailyBudgetPostgresTest {

    private static final String FAQ = "support-faq";
    private static final String SUMMARY = "support-summary";
    private static final String ZERO = "support-zero";
    private static final String MONTHLY_ONLY = "monthly-only";
    private static final long ESTIMATE = 6_000L;
    private static final LocalDate NOVEMBER_30 = LocalDate.parse("2026-11-30");
    private static final LocalDate DECEMBER_1 = LocalDate.parse("2026-12-01");
    private static final StubMessagesServer PROVIDER = new StubMessagesServer();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
        .withInitScript("ddl/operations-schema.sql");

    @Autowired
    private AiUsageMeterUseCase meter;

    @Autowired
    private AiUsageReservationOperationUseCase keyedMeter;

    @Autowired
    private AiUsageMeterProcessor meterProcessor;

    @Autowired
    private AiBudgetProcessor budget;

    @Autowired
    private AiUsageInternalUseCase internal;

    @Autowired
    private AiUsageMaintenanceUseCase maintenance;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private TestClock clock;

    @Autowired
    private AiClient aiClient;

    @DynamicPropertySource
    static void stubEndpoint(DynamicPropertyRegistry registry) {
        registry.add("ai.base-url", PROVIDER::baseUrl);
    }

    @AfterAll
    static void stopStub() {
        PROVIDER.close();
    }

    @BeforeEach
    void setUp() {
        jdbc.update("delete from operations.ai_usage_reservation_operation");
        jdbc.update("delete from operations.ai_usage_call");
        jdbc.update("delete from operations.ai_usage_day");
        jdbc.update("delete from operations.ai_usage_month");
        clock.set("2026-11-30T14:59:59Z");
    }

    @Test
    void settlesAndSweepsOnOriginalSeoulDateAcrossUtcMonthBoundary() {
        clock.set("2026-11-29T14:59:59Z");
        long beforePolicy = meter.reserve(command(FAQ)).callId();
        assertThat(dailyDate(beforePolicy)).isNull();

        clock.set("2026-11-30T14:59:59Z");
        long november = meter.reserve(command(FAQ)).callId();
        assertThat(dailyDate(november)).isEqualTo(NOVEMBER_30);

        clock.set("2026-11-30T15:00:00Z");
        var firstDecember = meter.reserve(command(FAQ));
        assertThat(firstDecember.period()).isEqualTo("2026-11");
        assertThat(dailyDate(firstDecember.callId())).isEqualTo(DECEMBER_1);

        clock.set("2026-12-01T00:00:00Z");
        var secondDecember = meter.reserve(command(FAQ));
        assertThat(secondDecember.period()).isEqualTo("2026-12");
        assertThat(dailyDate(secondDecember.callId())).isEqualTo(DECEMBER_1);
        assertThatThrownBy(() -> meter.reserve(command(FAQ))).isInstanceOf(AiDailyBudgetExceededException.class);
        assertThat(day(DECEMBER_1, FAQ)).isEqualTo(new Totals(2 * ESTIMATE, 0));
        assertThat(month("2026-12")).isEqualTo(new Totals(ESTIMATE, 0));

        clock.set("2026-12-02T01:00:00Z");
        assertThat(meter.settle(completed(november)).applied()).isTrue();
        assertThat(meter.settle(completed(november)).applied()).isFalse();
        assertThat(meter.settle(notSent(beforePolicy)).applied()).isTrue();

        assertThat(maintenance.abandonStale()).isEqualTo(2);
        assertThat(maintenance.abandonStale()).isZero();
        assertThat(meter.settle(completed(firstDecember.callId())).applied()).isFalse();
        assertThat(status(secondDecember.callId())).isEqualTo("ABANDONED");
        assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(7_000, 7_000));
        assertThat(day(DECEMBER_1, FAQ)).isEqualTo(new Totals(2 * ESTIMATE, 2 * ESTIMATE));
        assertThat(month("2026-11")).isEqualTo(new Totals(13_000, 13_000));
        assertThat(month("2026-12")).isEqualTo(new Totals(ESTIMATE, ESTIMATE));
        assertThat(count("ai_usage_day")).isEqualTo(2);
    }

    @Test
    void concurrentDailyReservationsHaveNoPartialRowsAndKeepOtherFeatureAvailable() throws Exception {
        assertThat(concurrently(() -> attempt(FAQ))).containsExactlyInAnyOrder(
            Result.ACCEPTED, Result.ACCEPTED, Result.DAY, Result.DAY, Result.DAY, Result.DAY);
        assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(2 * ESTIMATE, 0));
        assertThat(month("2026-11")).isEqualTo(new Totals(2 * ESTIMATE, 0));
        assertThat(count("ai_usage_call")).isEqualTo(2);
        assertThat(count("ai_usage_month")).isEqualTo(1);
        assertThat(count("ai_usage_day")).isEqualTo(1);

        var before = jdbc.queryForMap("select * from operations.ai_usage_month where period = '2026-11'");
        clock.set("2026-11-30T14:59:59.500Z");
        assertThat(attempt(FAQ)).isEqualTo(Result.DAY);
        assertThat(jdbc.queryForMap("select * from operations.ai_usage_month where period = '2026-11'")).isEqualTo(before);
        assertThat(attempt(SUMMARY)).isEqualTo(Result.ACCEPTED);
        assertThat(day(NOVEMBER_30, SUMMARY)).isEqualTo(new Totals(ESTIMATE, 0));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void onlyTheReservationThatFillsTheDailyFaqBudgetReachesTheProvider(CapturedOutput output) throws Exception {
        assertThat(meter.reserve(command(FAQ)).estimateCostMicros()).isEqualTo(ESTIMATE);
        var summary = new AiUsageReserveCommand(SUMMARY, null, null, "test-small", 500, 1_000, 0, false);
        assertThat(meter.reserve(summary).estimateCostMicros()).isEqualTo(3_000);
        var summaryBefore = day(NOVEMBER_30, SUMMARY);

        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var releaseReply = new CountDownLatch(1);
        PROVIDER.reply(ok("Synthetic FAQ reply", "end_turn").heldUntil(releaseReply));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var completions = new ExecutorCompletionService<DispatchAttempt>(executor);
            try {
                for (String callerRef : List.of("faq:daily-race-a", "faq:daily-race-b")) {
                    completions.submit(() -> {
                        ready.countDown();
                        start.await();
                        return dispatchFaq(callerRef);
                    });
                }
                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                start.countDown();

                var first = completions.poll(8, TimeUnit.SECONDS);
                assertThat(first).as("공급자 응답을 풀기 전에 일 예산 거절이 반환된다").isNotNull();
                var denied = first.get();
                assertThat(denied.failure()).isEqualTo(AiException.Reason.METERING_FAILED);
                assertThat(output).contains(AiDailyBudgetExceededException.class.getName());

                var contender = jdbc.queryForMap("""
                    select caller_ref, status, estimate_cost_micros from operations.ai_usage_call where caller_ref in (?, ?)
                    """, "faq:daily-race-a", "faq:daily-race-b");
                String approvedRef = (String) contender.get("caller_ref");
                assertThat(approvedRef).isNotEqualTo(denied.callerRef());
                assertThat(contender).containsEntry("status", "PENDING").containsEntry("estimate_cost_micros", ESTIMATE);
                assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(2 * ESTIMATE, 0));
                assertThat(month("2026-11")).isEqualTo(new Totals(2 * ESTIMATE + 3_000, 0));
                assertThat(day(NOVEMBER_30, SUMMARY)).isEqualTo(summaryBefore);
                assertThat(count("ai_usage_call")).isEqualTo(3);

                releaseReply.countDown();
                var second = completions.poll(12, TimeUnit.SECONDS);
                assertThat(second).isNotNull();
                assertThat(second.get()).isEqualTo(new DispatchAttempt(approvedRef, null));
                assertThat(PROVIDER.received()).singleElement().satisfies(request ->
                    assertThat(request.body()).contains(approvedRef).doesNotContain(denied.callerRef()));
                assertThat(day(NOVEMBER_30, SUMMARY)).isEqualTo(summaryBefore);
                assertThat(meter.reserve(summary).estimateCostMicros()).isEqualTo(3_000);
                assertThat(day(NOVEMBER_30, SUMMARY)).isEqualTo(new Totals(ESTIMATE, 0));
            } finally {
                start.countDown();
                releaseReply.countDown();
            }
        }
    }

    private DispatchAttempt dispatchFaq(String callerRef) {
        String prompt = callerRef + "q".repeat(2_000 - callerRef.length());
        try {
            var result = aiClient.complete(AiRequest.of(FAQ, null, prompt).withCallerRef(callerRef));
            assertThat(result.text()).isEqualTo("Synthetic FAQ reply");
            return new DispatchAttempt(callerRef, null);
        } catch (AiException failure) {
            return new DispatchAttempt(callerRef, failure.reason());
        }
    }

    private record DispatchAttempt(String callerRef, AiException.Reason failure) {
    }

    @Test
    void differentUtcMonthsCompeteForTheSameSeoulDailyRow() throws Exception {
        Instant beforeUtcMidnight = Instant.parse("2026-11-30T23:59:59Z");
        Instant afterUtcMidnight = Instant.parse("2026-12-01T00:00:00Z");
        List<Callable<Result>> requests = List.of(
            () -> attempt(() -> budget.tryReserve(command(SUMMARY), AiUsageCall.LOCAL_OWNER_SERVICE, beforeUtcMidnight)),
            () -> attempt(() -> budget.tryReserve(command(SUMMARY), AiUsageCall.LOCAL_OWNER_SERVICE, afterUtcMidnight)));

        assertThat(concurrently(requests)).containsExactlyInAnyOrder(Result.ACCEPTED, Result.DAY);
        assertThat(day(DECEMBER_1, SUMMARY)).isEqualTo(new Totals(ESTIMATE, 0));
        assertThat(count("ai_usage_month")).isOne();
        assertThat(count("ai_usage_call")).isOne();
        assertThat(count("ai_usage_day")).isOne();
    }

    @Test
    void concurrentRequestsThatExceedBothLimitsKeepExistingMonthlyDecision() throws Exception {
        for (int index = 0; index < 3; index++) {
            assertThat(dailyDate(meter.reserve(command(MONTHLY_ONLY)).callId())).isNull();
        }
        assertThat(concurrently(() -> attempt(FAQ))).containsExactlyInAnyOrder(
            Result.ACCEPTED, Result.ACCEPTED, Result.MONTH, Result.MONTH, Result.MONTH, Result.MONTH);
        assertThat(month("2026-11")).isEqualTo(new Totals(30_000, 0));
        assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(2 * ESTIMATE, 0));
        assertThat(count("ai_usage_call")).isEqualTo(5);
    }

    @Test
    void zeroLimitRejectsZeroEstimateWithoutCreatingRowsOrChangingCallerError() {
        var freeWithoutDaily = new AiUsageReserveCommand(MONTHLY_ONLY, null, null, "test-free", 1, 2, 0, false);
        var freeWithZeroLimit = new AiUsageReserveCommand(ZERO, null, null, "test-free", 1, 2, 0, false);
        assertThatThrownBy(() -> meter.reserve(freeWithZeroLimit)).isInstanceOf(AiDailyBudgetExceededException.class);
        assertThatThrownBy(() -> internal.reserve(new AiUsageInternalReserveCommand("support-service", freeWithZeroLimit)))
            .isInstanceOfSatisfying(AiUsageException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(AiUsageErrorCode.LEDGER_UNAVAILABLE));
        assertLedgerEmpty();
        assertThat(meter.reserve(freeWithoutDaily).estimateCostMicros()).isZero();
        assertThat(count("ai_usage_day")).isZero();
    }

    @Test
    void failureToInsertCallRollsBackNewMonthAndDayRows() {
        jdbc.execute("alter table operations.ai_usage_call add constraint synthetic_save_failure check (caller_ref <> 'test:reject')");
        try {
            var rejected = new AiUsageReserveCommand(FAQ, null, "test:reject", "test-small", 1_000, 2_000, 0, false);
            assertThatThrownBy(() -> meter.reserve(rejected)).isInstanceOf(DataIntegrityViolationException.class);
            assertLedgerEmpty();
        } finally {
            jdbc.execute("alter table operations.ai_usage_call drop constraint synthetic_save_failure");
        }
        assertThat(attempt(FAQ)).isEqualTo(Result.ACCEPTED);
    }

    @Test
    void dailyUpdateFailureKeepsCallPendingAndBothCountersConsistent() {
        long callId = meter.reserve(command(FAQ)).callId();
        jdbc.execute("alter table operations.ai_usage_day add constraint synthetic_settle_failure check (settled_micros = 0)");
        clock.set("2026-12-02T01:00:00Z");
        try {
            assertThatThrownBy(() -> meter.settle(completed(callId))).isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> maintenance.abandonStale()).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(status(callId)).isEqualTo("PENDING");
            assertThat(month("2026-11")).isEqualTo(new Totals(ESTIMATE, 0));
            assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(ESTIMATE, 0));
        } finally {
            jdbc.execute("alter table operations.ai_usage_day drop constraint synthetic_settle_failure");
        }
        assertThat(maintenance.abandonStale()).isOne();
        assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(ESTIMATE, ESTIMATE));
        assertThat(status(callId)).isEqualTo("ABANDONED");
    }

    @Test
    void settlementRacingSweepChargesOriginalDayExactlyOnce() throws Exception {
        long callId = meter.reserve(command(FAQ)).callId();
        clock.set("2026-12-02T01:00:00Z");
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            Future<Boolean> settlement = executor.submit(() -> {
                start.await();
                return meter.settle(notSent(callId)).applied();
            });
            Future<Integer> sweep = executor.submit(() -> {
                start.await();
                return maintenance.abandonStale();
            });
            start.countDown();
            boolean settled = settlement.get(20, TimeUnit.SECONDS);
            assertThat(sweep.get(20, TimeUnit.SECONDS)).isEqualTo(settled ? 0 : 1);
            long charge = settled ? 0 : ESTIMATE;
            assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(charge, charge));
            assertThat(month("2026-11")).isEqualTo(new Totals(charge, charge));
            assertThat(count("ai_usage_day")).isOne();
        }
    }

    @Test
    void sameOperationAllowsOnlyOneDispatchEvenAcrossMonthAndDay() throws Exception {
        var input = command(FAQ);
        var results = concurrently(() -> keyedMeter.reserveOperation(input, "faq:job-1"));
        var first = results.stream().filter(AiUsageOperationReservation::permitsDispatch).findFirst().orElseThrow();

        assertThat(results).filteredOn(AiUsageOperationReservation::permitsDispatch).containsExactly(first);
        assertThat(results).filteredOn(AiUsageOperationReservation::replay).hasSize(5)
            .allSatisfy(replay -> {
                assertThat(replay.reservation()).isEqualTo(first.reservation());
                assertThat(replay.dailyBudgetDate()).isEqualTo(NOVEMBER_30);
            });
        assertThat(first.reservation().period()).isEqualTo("2026-11");
        assertThat(first.reservation().estimateCostMicros()).isEqualTo(ESTIMATE);
        assertThat(count("ai_usage_call")).isOne();
        assertThat(count("ai_usage_reservation_operation")).isOne();
        assertThat(month("2026-11")).isEqualTo(new Totals(ESTIMATE, 0));
        assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(ESTIMATE, 0));

        clock.set("2026-12-01T00:00:00Z");
        var nextMonth = keyedMeter.reserveOperation(input, "faq:job-1");
        assertThat(nextMonth.replay()).isTrue();
        assertThat(nextMonth.permitsDispatch()).isFalse();
        assertThat(nextMonth.reservation()).isEqualTo(first.reservation());
        assertThat(nextMonth.dailyBudgetDate()).isEqualTo(NOVEMBER_30);
        assertThat(count("ai_usage_month")).isOne();
        assertThat(count("ai_usage_day")).isOne();
    }

    @Test
    void changedInputConflictsButSameKeyInAnotherOwnerIsIndependent() {
        var first = meterProcessor.reserveOperation(command(MONTHLY_ONLY), "synthetic-one", "logical:operation");
        // Same estimated cost despite a different input/output split.
        var changed = new AiUsageReserveCommand(MONTHLY_ONLY, null, null, "test-small", 999, 2_010, 0, false);
        assertThatThrownBy(() -> meterProcessor.reserveOperation(changed, "synthetic-one", "logical:operation"))
            .isInstanceOf(AiUsageOperationConflictException.class);
        var second = meterProcessor.reserveOperation(command(MONTHLY_ONLY), "synthetic-two", "logical:operation");

        assertThat(first.permitsDispatch()).isTrue();
        assertThat(second.permitsDispatch()).isTrue();
        assertThat(second.reservation().callId()).isNotEqualTo(first.reservation().callId());
        assertThat(second.dailyBudgetDate()).isNull();
        assertThat(count("ai_usage_call")).isEqualTo(2);
        assertThat(count("ai_usage_reservation_operation")).isEqualTo(2);
        assertThat(count("ai_usage_day")).isZero();
        assertThat(month("2026-11")).isEqualTo(new Totals(2 * ESTIMATE, 0));
        assertThat(meterProcessor.settle(notSent(first.reservation().callId()), "synthetic-two").applied()).isFalse();
        assertThat(meterProcessor.settle(notSent(first.reservation().callId()), "synthetic-one").applied()).isTrue();
        assertThat(month("2026-11")).isEqualTo(new Totals(ESTIMATE, 0));
    }

    @Test
    void malformedInputCannotReplayAValidReceipt() {
        var valid = new AiUsageReserveCommand(FAQ, null, "?", "test-small", 1_000, 2_000, 0, false);
        var invalid = new AiUsageReserveCommand(FAQ, null, "\uD800", "test-small", 1_000, 2_000, 0, false);

        assertThat(keyedMeter.reserveOperation(valid, "faq:fingerprint").permitsDispatch()).isTrue();
        assertThatThrownBy(() -> keyedMeter.reserveOperation(invalid, "faq:fingerprint"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(count("ai_usage_call")).isOne();
        assertThat(count("ai_usage_reservation_operation")).isOne();
    }

    @Test
    void approvalIsDurableEvenWhenCallingTransactionRollsBack() {
        var input = command(FAQ);
        var first = new TransactionTemplate(transactions).execute(outer -> {
            var result = keyedMeter.reserveOperation(input, "faq:outer-transaction");
            outer.setRollbackOnly();
            return result;
        });

        assertThat(first.permitsDispatch()).isTrue();
        var replay = keyedMeter.reserveOperation(input, "faq:outer-transaction");
        assertThat(replay.replay()).isTrue();
        assertThat(replay.reservation()).isEqualTo(first.reservation());
        assertThat(month("2026-11")).isEqualTo(new Totals(ESTIMATE, 0));
        assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(ESTIMATE, 0));
    }

    @Test
    void simultaneousZeroLimitReplaysOneDecisionAndLeavesNoLedgerRows() throws Exception {
        var free = new AiUsageReserveCommand(ZERO, null, null, "test-free", 1, 2, 0, false);
        var decisions = concurrently(() -> keyedMeter.reserveOperation(free, "zero:job-1"));

        assertThat(decisions).allSatisfy(result -> {
            assertThat(result.decision()).isEqualTo(AiUsageOperationDecision.DAY_LIMIT);
            assertThat(result.reservation()).isNull();
            assertThat(result.permitsDispatch()).isFalse();
        });
        assertThat(decisions).filteredOn(result -> !result.replay()).hasSize(1);
        assertLedgerEmpty();
        assertThat(count("ai_usage_reservation_operation")).isOne();
    }

    @Test
    void dailyDenialRollsBackExistingMonthChangesAndRemainsAfterCapacityReturns() {
        long previous = meter.reserve(command(SUMMARY)).callId();
        var monthBefore = jdbc.queryForMap("select * from operations.ai_usage_month where period = '2026-11'");
        clock.set("2026-11-30T14:59:59.500Z");
        var denial = keyedMeter.reserveOperation(command(SUMMARY), "summary:job-1");

        assertThat(denial.decision()).isEqualTo(AiUsageOperationDecision.DAY_LIMIT);
        assertThat(denial.replay()).isFalse();
        assertThat(jdbc.queryForMap("select * from operations.ai_usage_month where period = '2026-11'")).isEqualTo(monthBefore);
        assertThat(count("ai_usage_call")).isOne();
        assertThat(day(NOVEMBER_30, SUMMARY)).isEqualTo(new Totals(ESTIMATE, 0));

        assertThat(meter.settle(notSent(previous)).applied()).isTrue();
        clock.set("2026-11-30T15:00:00Z");
        var replay = keyedMeter.reserveOperation(command(SUMMARY), "summary:job-1");
        assertThat(replay.replay()).isTrue();
        assertThat(replay.decision()).isEqualTo(AiUsageOperationDecision.DAY_LIMIT);
        assertThat(replay.permitsDispatch()).isFalse();
        assertThat(keyedMeter.reserveOperation(command(SUMMARY), "summary:job-2").permitsDispatch()).isTrue();
        assertThat(day(DECEMBER_1, SUMMARY)).isEqualTo(new Totals(ESTIMATE, 0));
    }

    @Test
    void monthlyDenialTakesPriorityAndReplaysWithoutUpdatingMonthlyCounters() {
        for (int index = 0; index < 4; index++) {
            meter.reserve(command(MONTHLY_ONLY));
        }
        long last = meter.reserve(command(SUMMARY)).callId();
        var denial = keyedMeter.reserveOperation(command(SUMMARY), "summary:month-limit");
        assertThat(denial.decision()).isEqualTo(AiUsageOperationDecision.MONTH_LIMIT);
        assertThat(denial.replay()).isFalse();
        assertThat(jdbc.queryForMap("select * from operations.ai_usage_month where period = '2026-11'").get("exceeded_at")).isNotNull();
        assertThat(meter.settle(notSent(last)).applied()).isTrue();
        var monthBefore = jdbc.queryForMap("select * from operations.ai_usage_month where period = '2026-11'");

        var replay = keyedMeter.reserveOperation(command(SUMMARY), "summary:month-limit");
        assertThat(replay.replay()).isTrue();
        assertThat(replay.decision()).isEqualTo(AiUsageOperationDecision.MONTH_LIMIT);
        assertThat(replay.permitsDispatch()).isFalse();
        assertThat(jdbc.queryForMap("select * from operations.ai_usage_month where period = '2026-11'")).isEqualTo(monthBefore);
        assertThat(day(NOVEMBER_30, SUMMARY)).isEqualTo(new Totals(0, 0));
    }

    @Test
    void failureToCompleteDecisionRollsBackClaimAndReservation() {
        jdbc.execute("alter table operations.ai_usage_reservation_operation add constraint synthetic_decision_failure check (decision is null)");
        try {
            assertThatThrownBy(() -> keyedMeter.reserveOperation(command(FAQ), "faq:retryable-save"))
                .isInstanceOf(DataIntegrityViolationException.class);
            assertLedgerEmpty();
            assertThat(count("ai_usage_reservation_operation")).isZero();
        } finally {
            jdbc.execute("alter table operations.ai_usage_reservation_operation drop constraint synthetic_decision_failure");
        }
        assertThat(keyedMeter.reserveOperation(command(FAQ), "faq:retryable-save").permitsDispatch()).isTrue();
    }

    @Test
    void replayAfterSweepAndCallRetentionNeverNewlyReservesOrSettles() {
        var input = command(FAQ);
        var first = keyedMeter.reserveOperation(input, "faq:response-lost");
        long call = first.reservation().callId();

        clock.set("2026-12-02T01:00:00Z");
        assertThat(maintenance.abandonStale()).isOne();
        assertThat(status(call)).isEqualTo("ABANDONED");
        var recovered = keyedMeter.reserveOperation(input, "faq:response-lost");
        assertThat(recovered.replay()).isTrue();
        assertThat(recovered.permitsDispatch()).isFalse();
        assertThat(recovered.reservation()).isEqualTo(first.reservation());
        assertThat(recovered.dailyBudgetDate()).isEqualTo(NOVEMBER_30);
        assertThat(meter.settle(completed(call)).applied()).isFalse();

        clock.set("2028-01-10T00:00:00Z");
        assertThat(maintenance.deleteExpired()).isOne();
        assertThat(keyedMeter.reserveOperation(input, "faq:response-lost")).isEqualTo(recovered);
        assertThat(count("ai_usage_call")).isZero();
        assertThat(count("ai_usage_reservation_operation")).isOne();
        assertThat(count("ai_usage_month")).isOne();
        assertThat(count("ai_usage_day")).isOne();
        assertThat(month("2026-11")).isEqualTo(new Totals(ESTIMATE, ESTIMATE));
        assertThat(day(NOVEMBER_30, FAQ)).isEqualTo(new Totals(ESTIMATE, ESTIMATE));
    }

    private void assertLedgerEmpty() {
        assertThat(count("ai_usage_month")).isZero();
        assertThat(count("ai_usage_day")).isZero();
        assertThat(count("ai_usage_call")).isZero();
    }

    private Result attempt(String feature) {
        return attempt(() -> meter.reserve(command(feature)));
    }

    private static Result attempt(Runnable reserve) {
        try {
            reserve.run();
            return Result.ACCEPTED;
        } catch (AiDailyBudgetExceededException ignored) {
            return Result.DAY;
        } catch (AiBudgetExceededException ignored) {
            return Result.MONTH;
        }
    }

    private static <T> List<T> concurrently(Callable<T> action) throws Exception {
        return concurrently(Collections.nCopies(6, action));
    }

    private static <T> List<T> concurrently(List<Callable<T>> requests) throws Exception {
        try (var executor = Executors.newFixedThreadPool(requests.size())) {
            var ready = new CountDownLatch(requests.size());
            var start = new CountDownLatch(1);
            var tasks = new ArrayList<Future<T>>();
            for (Callable<T> action : requests) {
                tasks.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return action.call();
                }));
            }
            boolean allReady = ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            assertThat(allReady).isTrue();
            var results = new ArrayList<T>();
            for (Future<T> task : tasks) {
                results.add(task.get(20, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private LocalDate dailyDate(long callId) {
        return jdbc.queryForObject("select daily_budget_date from operations.ai_usage_call where id = ?", LocalDate.class, callId);
    }

    private String status(long callId) {
        return jdbc.queryForObject("select status from operations.ai_usage_call where id = ?", String.class, callId);
    }

    private Totals day(LocalDate date, String feature) {
        return jdbc.queryForObject("""
            select reserved_micros, settled_micros from operations.ai_usage_day where budget_date = ? and feature = ?
            """, (row, ignored) -> new Totals(row.getLong("reserved_micros"), row.getLong("settled_micros")), date, feature);
    }

    private Totals month(String period) {
        return jdbc.queryForObject("""
            select reserved_micros, settled_micros from operations.ai_usage_month where period = ?
            """, (row, ignored) -> new Totals(row.getLong("reserved_micros"), row.getLong("settled_micros")), period);
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from operations." + table, Long.class);
    }

    private static AiUsageReserveCommand command(String feature) {
        return new AiUsageReserveCommand(feature, null, null, "test-small", 1_000, 2_000, 0, false);
    }

    private static AiUsageSettleCommand completed(long callId) {
        return new AiUsageSettleCommand(callId, AiUsageStatus.COMPLETED, new AiTokenUsage(2_000, 1_000, 0, 0),
            "test-small", null, null, null, 1);
    }

    private static AiUsageSettleCommand notSent(long callId) {
        return new AiUsageSettleCommand(callId, AiUsageStatus.NOT_SENT, null, null, null, null, null, 1);
    }

    private enum Result {
        ACCEPTED,
        MONTH,
        DAY
    }

    private record Totals(long reserved, long settled) {
    }

    @TestConfiguration
    static class ClockConfiguration {

        @Bean
        @Primary
        TestClock dailyBudgetClock() {
            return new TestClock();
        }
    }

    static final class TestClock extends Clock {

        private final AtomicReference<Instant> time;
        private final ZoneId zone;

        TestClock() {
            this(new AtomicReference<>(Instant.parse("2026-11-30T14:59:59Z")), ZoneOffset.UTC);
        }

        private TestClock(AtomicReference<Instant> time, ZoneId zone) {
            this.time = time;
            this.zone = zone;
        }

        void set(String value) {
            time.set(Instant.parse(value));
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new TestClock(time, zone);
        }

        @Override
        public Instant instant() {
            return time.get();
        }
    }
}
