package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse.Group;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse.Tokens;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter.SupportFaqDailyUsagePresenter;
import com.commercefoundry.domainlayer.aiusage.application.command.SupportFaqDailyCostDay;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import com.commercefoundry.domainlayer.aiusage.application.port.in.SupportFaqDailyUsageUseCase;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDailyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageMonthlyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageDailyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageMonthlyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.application.service.SupportFaqDailyUsageFacade;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.AiUsageCostOverviewProcessor;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.AiUsageMonthlyBudgetReadProcessor;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.SupportFaqDailyUsageProcessor;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.SupportFaqFailureObservationProcessor;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiBudgetPeriod;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.DailyCost;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.ModelCost;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageMonthlyBudget;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageStatus;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqDailyFailureObservation;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqFailureObservation;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqFailureObservation.FailureCounts;
import com.commercefoundry.global.properties.AiUsageProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.sql.init.mode=never", "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false",
    "operations.ai.budget.zone=Asia/Seoul"
})
@Import({
    AiUsageCostQueryAdapter.class, AiUsageCostQueryPostgresTest.Config.class, AiUsageCostOverviewProcessor.class,
    AiUsageMonthlyBudgetReadProcessor.class, AiUsageMonthRepositoryAdapter.class,
    SupportFaqDailyUsageFacade.class, SupportFaqDailyUsageProcessor.class, SupportFaqDailyUsagePresenter.class,
    SupportFaqFailureObservationProcessor.class
})
class AiUsageCostQueryPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);
    private static final YearMonth DECEMBER = NOVEMBER.plusMonths(1);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final ZoneId LOS_ANGELES = ZoneId.of("America/Los_Angeles");
    private static final LocalDate NOVEMBER_30 = LocalDate.of(2026, 11, 30);
    private static final LocalDate DECEMBER_1 = NOVEMBER_30.plusDays(1);
    private static final LocalDate DECEMBER_2 = DECEMBER_1.plusDays(1);
    private static final LocalDate DECEMBER_3 = DECEMBER_2.plusDays(1);
    private static final Instant MONTH_START = Instant.parse("2026-11-30T15:00:00Z");
    private static final Instant PREVIOUS_DAY_START = Instant.parse("2026-11-29T15:00:00Z");
    private static final Instant NEXT_DAY_START = Instant.parse("2026-12-01T15:00:00Z");
    private static final Instant AS_OF = MONTH_START.plusSeconds(50);

    @Autowired SupportFaqDailyUsageUseCase dailyInput;
    @Autowired SupportFaqFailureObservationProcessor failureObservation;
    @Autowired AiUsageDailyCostQueryPort query;
    @Autowired AiUsageMonthlyCostQueryPort monthlyQuery;
    @Autowired AiUsageCostOverviewProcessor overview;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoSpyBean AiUsageCostQueryAdapter costAdapter;
    @MockitoSpyBean AiUsageProperties properties;

    @TestConfiguration
    @EnableConfigurationProperties(AiUsageProperties.class)
    static class Config {
        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(0, 0);
        }
    }

    @AfterEach
    void clearLedger() {
        jdbc.update("delete from operations.ai_usage_call");
        jdbc.update("delete from operations.ai_usage_month");
    }

    @Test
    void observesOnlySettledSupportFaqOutcomesFromTheCompletedOriginalCallDay() {
        Instant earlySettlement = PREVIOUS_DAY_START.plusSeconds(30);
        insert(1, PREVIOUS_DAY_START, earlySettlement, AiUsageStatus.COMPLETED, "openai", "shared", "shared", 0, 0L, AiTokenUsage.ZERO);
        insert(2, PREVIOUS_DAY_START, earlySettlement, AiUsageStatus.UNUSABLE, "openai", "shared", "shared", 0, 0L, AiTokenUsage.ZERO);
        Instant lastCall = MONTH_START.minus(1, ChronoUnit.MICROS);
        insert(3, lastCall, lastCall, AiUsageStatus.FAILED, "openai", "shared", null, 0, 0L, AiTokenUsage.ZERO);
        insert(4, PREVIOUS_DAY_START, MONTH_START, AiUsageStatus.TIMEOUT, "openai", "shared", null, 13, 13L, AiTokenUsage.ZERO);
        insert(5, PREVIOUS_DAY_START, earlySettlement, AiUsageStatus.NOT_SENT, "openai", "shared", null, 3, 0L, AiTokenUsage.ZERO);
        insert(6, PREVIOUS_DAY_START, earlySettlement, AiUsageStatus.ABANDONED, "openai", "shared", null, 18, 18L, AiTokenUsage.ZERO);
        insert(7, PREVIOUS_DAY_START, null, AiUsageStatus.PENDING, "openai", "shared", null, 20, null, AiTokenUsage.ZERO);
        insert(8, PREVIOUS_DAY_START.minus(1, ChronoUnit.MICROS), earlySettlement, AiUsageStatus.FAILED,
            "openai", "shared", null, 0, 0L, AiTokenUsage.ZERO);
        insert(9, MONTH_START, MONTH_START, AiUsageStatus.FAILED, "openai", "shared", null, 0, 0L, AiTokenUsage.ZERO);
        for (long id : new long[] {10, 11, 12}) {
            insert(id, PREVIOUS_DAY_START, earlySettlement, AiUsageStatus.FAILED, "openai", "shared", null, 0, 0L, AiTokenUsage.ZERO);
        }
        jdbc.update("update operations.ai_usage_call set feature = 'product-draft' where id = 10");
        jdbc.update("update operations.ai_usage_call set owner_service = 'operations-service' where id = 11");
        jdbc.update("update operations.ai_usage_call set owner_service = null where id = 12");

        var atCutoff = failureObservation.read(NOVEMBER_30, DECEMBER_1, MONTH_START);
        assertThat(atCutoff).isEqualTo(new SupportFaqFailureObservation(1, 1, 1, 0, 1, 2, 1));
        assertThat(atCutoff.failureCounts()).contains(new FailureCounts(2, 3));

        var afterCutoff = failureObservation.read(NOVEMBER_30, DECEMBER_1, MONTH_START.plusNanos(100));
        assertThat(afterCutoff).isEqualTo(new SupportFaqFailureObservation(1, 1, 1, 1, 1, 1, 1));
        assertThat(afterCutoff.failureCounts()).contains(new FailureCounts(3, 4));
    }

    @Test
    void distinguishesUnobservedDenominatorsFromObservedZeroFailures() {
        var empty = failureObservation.read(DECEMBER_1, DECEMBER_2, NEXT_DAY_START);
        assertThat(empty).isEqualTo(new SupportFaqFailureObservation(0, 0, 0, 0, 0, 0, 0));
        assertThat(empty.failureCounts()).isEmpty();

        closed(1, AiUsageStatus.NOT_SENT, null, 0, AiTokenUsage.ZERO);
        closed(2, AiUsageStatus.ABANDONED, null, 18, AiTokenUsage.ZERO);
        insert(3, MONTH_START, null, AiUsageStatus.PENDING, "openai", "shared", null, 20, null, AiTokenUsage.ZERO);
        var excluded = failureObservation.read(DECEMBER_1, DECEMBER_2, NEXT_DAY_START);
        assertThat(excluded).isEqualTo(new SupportFaqFailureObservation(0, 0, 0, 0, 1, 1, 1));
        assertThat(excluded.failureCounts()).isEmpty();

        closed(4, AiUsageStatus.COMPLETED, "shared", 0, AiTokenUsage.ZERO);
        assertThat(failureObservation.read(DECEMBER_1, DECEMBER_2, NEXT_DAY_START).failureCounts()).contains(new FailureCounts(0, 1));
    }

    @Test
    void validatesPeriodCompletionInTheConfiguredBudgetZone() {
        ZoneId zone = ZoneId.of("America/New_York");
        doReturn(new AiUsageProperties.Budget(null, zone, "0.8", List.of())).when(properties).budget();
        LocalDate march8 = LocalDate.of(2026, 3, 8);
        Instant startsAt = Instant.parse("2026-03-08T05:00:00Z");
        Instant endsAt = Instant.parse("2026-03-09T04:00:00Z");
        insert(1, startsAt.minus(1, ChronoUnit.MICROS), startsAt, AiUsageStatus.FAILED, null, "shared", null, 0, 0L, AiTokenUsage.ZERO);
        insert(2, startsAt, startsAt, AiUsageStatus.COMPLETED, "openai", "shared", "shared", 0, 0L, AiTokenUsage.ZERO);

        assertThatThrownBy(() -> failureObservation.read(march8, march8.plusDays(1), endsAt.minusNanos(100)))
            .isInstanceOfSatisfying(AiUsageException.class, e -> assertThat(e.getErrorCode()).isEqualTo(AiUsageErrorCode.INVALID_DAILY_WINDOW));
        assertThat(failureObservation.read(march8, march8.plusDays(1), endsAt).failureCounts()).contains(new FailureCounts(0, 1));
        assertThatThrownBy(() -> failureObservation.readDaily(march8, march8.plusDays(1), endsAt.minusNanos(100)))
            .isInstanceOfSatisfying(AiUsageException.class, e -> assertThat(e.getErrorCode()).isEqualTo(AiUsageErrorCode.INVALID_DAILY_WINDOW));
        assertThat(failureObservation.readDaily(march8, march8.plusDays(1), endsAt)).containsExactly(day(march8, 1, 0, 0, 0, 0, 0, 0));
    }

    @Test
    void acceptsAtMostThirtyOneNonEmptyCallDays() {
        var end = DECEMBER_1.plusDays(31);
        var cutoff = end.atStartOfDay(SEOUL).toInstant();
        assertThat(failureObservation.read(DECEMBER_1, end, cutoff).failureCounts()).isEmpty();
        assertInvalidFailureWindow(DECEMBER_1, end.plusDays(1), cutoff.plus(1, ChronoUnit.DAYS));
        assertInvalidFailureWindow(DECEMBER_1, DECEMBER_1, cutoff);
        assertInvalidFailureWindow(DECEMBER_2, DECEMBER_1, cutoff);
        assertInvalidFailureWindow(null, end, cutoff);
    }

    private void assertInvalidFailureWindow(LocalDate from, LocalDate to, Instant asOf) {
        assertThatThrownBy(() -> failureObservation.read(from, to, asOf))
            .isInstanceOfSatisfying(AiUsageException.class, e -> assertThat(e.getErrorCode()).isEqualTo(AiUsageErrorCode.INVALID_DAILY_WINDOW));
    }

    @Test
    void distinguishesLedgerFailureFromAnEmptyObservation() {
        doThrow(new DataAccessResourceFailureException("synthetic failure"))
            .when(costAdapter).readSupportFaqFailures(MONTH_START, NEXT_DAY_START, NEXT_DAY_START);
        assertThatThrownBy(() -> failureObservation.read(DECEMBER_1, DECEMBER_2, NEXT_DAY_START))
            .isInstanceOfSatisfying(AiUsageException.class, e -> assertThat(e.getErrorCode()).isEqualTo(AiUsageErrorCode.LEDGER_UNAVAILABLE));
    }

    @Test
    void splitsFailureObservationAtTheSeoulMidnightAndSumsToThePeriodRead() {
        Instant end = DECEMBER_3.atStartOfDay(SEOUL).toInstant();
        Instant earlySettlement = PREVIOUS_DAY_START.plusSeconds(30);
        Instant lastNovemberCall = MONTH_START.minus(1, ChronoUnit.MICROS);
        insert(1, lastNovemberCall, lastNovemberCall, AiUsageStatus.FAILED, "openai", "shared", null, 0, 0L, AiTokenUsage.ZERO);
        insert(2, PREVIOUS_DAY_START, earlySettlement, AiUsageStatus.UNUSABLE, "openai", "shared", "shared", 0, 0L, AiTokenUsage.ZERO);
        insert(3, PREVIOUS_DAY_START, end, AiUsageStatus.TIMEOUT, "openai", "shared", null, 13, 13L, AiTokenUsage.ZERO);
        closed(4, AiUsageStatus.COMPLETED, "shared", 0, AiTokenUsage.ZERO);
        closed(5, AiUsageStatus.NOT_SENT, null, 0, AiTokenUsage.ZERO);
        closed(6, AiUsageStatus.ABANDONED, null, 18, AiTokenUsage.ZERO);
        insert(7, MONTH_START, null, AiUsageStatus.PENDING, "openai", "shared", null, 20, null, AiTokenUsage.ZERO);
        insert(8, PREVIOUS_DAY_START.minus(1, ChronoUnit.MICROS), earlySettlement, AiUsageStatus.FAILED,
            "openai", "shared", null, 0, 0L, AiTokenUsage.ZERO);
        insert(9, end, end, AiUsageStatus.FAILED, "openai", "shared", null, 0, 0L, AiTokenUsage.ZERO);
        for (long id : new long[] {10, 11, 12}) {
            insert(id, NEXT_DAY_START, NEXT_DAY_START.plusSeconds(1), AiUsageStatus.FAILED, "openai", "shared", null, 0, 0L, AiTokenUsage.ZERO);
        }
        jdbc.update("update operations.ai_usage_call set feature = 'product-draft' where id = 10");
        jdbc.update("update operations.ai_usage_call set owner_service = 'operations-service' where id = 11");
        jdbc.update("update operations.ai_usage_call set owner_service = null where id = 12");

        var atEnd = failureObservation.readDaily(NOVEMBER_30, DECEMBER_3, end);
        assertThat(atEnd).containsExactly(
            day(NOVEMBER_30, 0, 1, 1, 0, 0, 1, 0), day(DECEMBER_1, 1, 0, 0, 0, 1, 1, 1), day(DECEMBER_2, 0, 0, 0, 0, 0, 0, 0));
        assertThat(atEnd).extracting(daily -> daily.observation().failureCounts())
            .containsExactly(Optional.of(new FailureCounts(2, 2)), Optional.of(new FailureCounts(0, 1)), Optional.empty());
        assertThat(sum(atEnd)).isEqualTo(failureObservation.read(NOVEMBER_30, DECEMBER_3, end));

        // 정산 시각과 같은 컷오프는 제외 경계이고, 1나노초 뒤는 마이크로초 올림으로 그 정산을 포함한다.
        var afterEnd = failureObservation.readDaily(NOVEMBER_30, DECEMBER_3, end.plusNanos(1));
        assertThat(afterEnd).containsExactly(
            day(NOVEMBER_30, 0, 1, 1, 1, 0, 0, 0), day(DECEMBER_1, 1, 0, 0, 0, 1, 1, 1), day(DECEMBER_2, 0, 0, 0, 0, 0, 0, 0));
        assertThat(afterEnd.getFirst().observation().failureCounts()).contains(new FailureCounts(3, 3));
        assertThat(sum(afterEnd)).isEqualTo(failureObservation.read(NOVEMBER_30, DECEMBER_3, end.plusNanos(1)));
    }

    @Test
    void dailyFailureObservationReturnsEveryRequestedDayAndTranslatesLedgerFailure() {
        var end = DECEMBER_1.plusDays(31);
        var empty = failureObservation.readDaily(DECEMBER_1, end, end.atStartOfDay(SEOUL).toInstant());
        assertThat(empty).extracting(SupportFaqDailyFailureObservation::calledDate).containsExactlyElementsOf(DECEMBER_1.datesUntil(end).toList());
        assertThat(empty).allSatisfy(daily -> {
            assertThat(daily.observation()).isEqualTo(new SupportFaqFailureObservation(0, 0, 0, 0, 0, 0, 0));
            assertThat(daily.observation().failureCounts()).isEmpty();
        });

        doThrow(new DataAccessResourceFailureException("synthetic failure"))
            .when(costAdapter).readSupportFaqDailyFailures(DECEMBER_1, DECEMBER_2, NEXT_DAY_START);
        assertThatThrownBy(() -> failureObservation.readDaily(DECEMBER_1, DECEMBER_2, NEXT_DAY_START))
            .isInstanceOfSatisfying(AiUsageException.class, e -> assertThat(e.getErrorCode()).isEqualTo(AiUsageErrorCode.LEDGER_UNAVAILABLE));
    }

    private static SupportFaqDailyFailureObservation day(LocalDate date, long completed, long unusable, long failed, long timeout,
                                                         long notSent, long pending, long abandoned) {
        return new SupportFaqDailyFailureObservation(date,
            new SupportFaqFailureObservation(completed, unusable, failed, timeout, notSent, pending, abandoned));
    }

    private static SupportFaqFailureObservation sum(List<SupportFaqDailyFailureObservation> days) {
        return days.stream().map(SupportFaqDailyFailureObservation::observation)
            .reduce(new SupportFaqFailureObservation(0, 0, 0, 0, 0, 0, 0), (left, right) -> new SupportFaqFailureObservation(
                left.completedCount() + right.completedCount(), left.unusableCount() + right.unusableCount(),
                left.failedCount() + right.failedCount(), left.timeoutCount() + right.timeoutCount(),
                left.notSentCount() + right.notSentCount(), left.pendingCount() + right.pendingCount(),
                left.abandonedCount() + right.abandonedCount()));
    }

    @Test
    void attributesDelayedSettlementToTheOriginalSeoulCallDayWithExclusiveCutoffs() {
        Instant lateSettlement = MONTH_START.plusSeconds(20);
        var usage = new AiTokenUsage(8, 3, 2, 9);
        insert(1, PREVIOUS_DAY_START.minus(1, ChronoUnit.MICROS), PREVIOUS_DAY_START, AiUsageStatus.COMPLETED,
            "openai", "requested", "answered", 80, 70L, usage);
        insert(2, PREVIOUS_DAY_START, lateSettlement, AiUsageStatus.COMPLETED, "openai", "requested", "answered", 80, 70L, usage);
        insert(3, MONTH_START.minus(1, ChronoUnit.MICROS), lateSettlement, AiUsageStatus.COMPLETED,
            "openai", "requested", "answered", 70, 60L, usage);
        insert(4, MONTH_START, MONTH_START.plusSeconds(1), AiUsageStatus.COMPLETED, "openai", "requested", "answered", 50, 40L, usage);
        insert(5, NEXT_DAY_START, null, AiUsageStatus.PENDING, "openai", "requested", null, 90, null, AiTokenUsage.ZERO);
        insert(6, lateSettlement, null, AiUsageStatus.PENDING, "openai", "new-call", null, 0, null, AiTokenUsage.ZERO);

        assertThat(query.readSupportFaq(NOVEMBER_30, DECEMBER_2, lateSettlement)).containsExactly(
            result(NOVEMBER_30, "openai", "requested", null, null, null, null, 150L),
            result(DECEMBER_1, "openai", "answered", usage, 40L, 40L, null, null));

        assertThat(query.readSupportFaq(NOVEMBER_30, DECEMBER_2, lateSettlement.plusNanos(100))).containsExactly(
            result(NOVEMBER_30, "openai", "answered", new AiTokenUsage(16, 6, 4, 18), 130L, 130L, null, null),
            result(DECEMBER_1, "openai", "answered", usage, 40L, 40L, null, null),
            result(DECEMBER_1, "openai", "new-call", null, null, null, null, 0L));

        assertThat(query.readSupportFaq(NOVEMBER_30, DECEMBER_2, NEXT_DAY_START.plusSeconds(1)))
            .extracting(AiUsageDailyCostQueryResult::model).containsExactly("answered", "answered", "new-call");
    }

    @Test
    void dailyInputKeepsTheSeoulCallDateAndDoesNotInventZeroRows() {
        Instant recorded = MONTH_START.plusSeconds(12);
        var measured = new AiTokenUsage(8, 3, 2, 9);
        insert(1, MONTH_START.minus(1, ChronoUnit.MICROS), recorded, AiUsageStatus.COMPLETED,
            "openai", "requested", "answered", 30, 17L, measured);
        insert(2, MONTH_START, recorded, AiUsageStatus.FAILED, null, "failed", null, 20, 0L, AiTokenUsage.ZERO);
        insert(3, MONTH_START, recorded, AiUsageStatus.COMPLETED, "openai", "different", null, 50, 50L, measured);
        jdbc.update("update operations.ai_usage_call set owner_service = 'operations-service' where id = 3");
        insert(4, MONTH_START, recorded, AiUsageStatus.COMPLETED, "openai", "different-feature", null, 60, 60L, measured);
        jdbc.update("update operations.ai_usage_call set feature = 'product-draft' where id = 4");

        var beforeSettlement = dailyInput.read(NOVEMBER_30, DECEMBER_2, recorded);
        assertThat(beforeSettlement.from()).isEqualTo(NOVEMBER_30);
        assertThat(beforeSettlement.to()).isEqualTo(DECEMBER_2);
        assertThat(beforeSettlement.zone()).isEqualTo(SEOUL.getId());
        assertThat(beforeSettlement.asOf()).isEqualTo(recorded);
        assertThat(beforeSettlement.groups()).containsExactly(
            new Group(NOVEMBER_30, "support-faq", "openai", "requested", "USD", null, null, null, null, 30L),
            new Group(DECEMBER_1, "support-faq", null, "failed", "USD", null, null, null, null, 20L));

        var afterSettlement = dailyInput.read(NOVEMBER_30, DECEMBER_2, recorded.plusNanos(100));
        assertThat(afterSettlement.groups()).containsExactly(
            new Group(NOVEMBER_30, "support-faq", "openai", "answered", "USD", new Tokens(8, 3, 2, 9), 17L, 17L, null, null),
            new Group(DECEMBER_1, "support-faq", null, "failed", "USD", null, 0L, null, null, null));
        assertThat(dailyInput.read(DECEMBER_2, DECEMBER_2.plusDays(1), AS_OF).groups()).isEmpty();
    }

    @Test
    void batchReadsDistinctCutoffsAndIgnoresUnrequestedDaysAndCallsAtTheCutoff() {
        Instant settlement = MONTH_START.plusSeconds(12);
        var measured = new AiTokenUsage(8, 3, 2, 9);
        insert(1, MONTH_START.minus(1, ChronoUnit.MICROS), settlement, AiUsageStatus.COMPLETED,
            "openai", "requested", "answered", 30, 17L, measured);
        insert(2, MONTH_START, settlement, AiUsageStatus.COMPLETED, "openai", "requested", "answered", 20, 0L, measured);
        insert(3, MONTH_START.minus(2, ChronoUnit.MICROS), null, AiUsageStatus.PENDING,
            "openai", "late", null, 50, null, AiTokenUsage.ZERO);
        insert(4, PREVIOUS_DAY_START.minus(1, ChronoUnit.MICROS), null, AiUsageStatus.PENDING,
            "openai", "unrequested", null, 60, null, AiTokenUsage.ZERO);
        insert(5, settlement.plus(1, ChronoUnit.MICROS), null, AiUsageStatus.PENDING,
            "openai", "outside-cutoff", null, 100, null, AiTokenUsage.ZERO);
        Instant novemberCutoff = MONTH_START.minus(2, ChronoUnit.MICROS);
        Instant decemberCutoff = settlement.plusNanos(100);
        LocalDate sparseDay = NOVEMBER_30.minusDays(2);

        var observed = dailyInput.readByDay(List.of(
            new SupportFaqDailyCostDay(DECEMBER_1, decemberCutoff),
            new SupportFaqDailyCostDay(sparseDay, AS_OF),
            new SupportFaqDailyCostDay(NOVEMBER_30, settlement)));

        assertThat(observed.zone()).isEqualTo(SEOUL.getId());
        assertThat(observed.days()).extracting(day -> day.calledDate()).containsExactly(sparseDay, NOVEMBER_30, DECEMBER_1);
        assertThat(observed.groups()).containsExactly(
            new Group(NOVEMBER_30, "support-faq", "openai", "late", "USD", null, null, null, null, 50L),
            new Group(NOVEMBER_30, "support-faq", "openai", "requested", "USD", null, null, null, null, 30L),
            new Group(DECEMBER_1, "support-faq", "openai", "answered", "USD", new Tokens(8, 3, 2, 9), 0L, 0L, null, null));
        var exact = dailyInput.readByDay(List.of(new SupportFaqDailyCostDay(NOVEMBER_30, novemberCutoff),
            new SupportFaqDailyCostDay(DECEMBER_1, decemberCutoff)));
        assertThat(exact.groups()).extracting(Group::calledDate).containsExactly(DECEMBER_1);
    }

    @Test
    void reconcilesBatchAndMonthlyCostsByProviderAndModelAcrossTheSeoulMonthBoundary() {
        Instant settlement = MONTH_START.plusSeconds(12);
        Instant afterSettlement = settlement.plus(1, ChronoUnit.MICROS);
        var novemberTokens = new AiTokenUsage(8, 3, 2, 9);
        var decemberTokens = new AiTokenUsage(5, 7, 0, 4);
        insert(1, MONTH_START.minus(1, ChronoUnit.MICROS), settlement, AiUsageStatus.COMPLETED,
            "openai", "requested", "shared", 30, 17L, novemberTokens);
        insert(2, MONTH_START, MONTH_START.plusSeconds(1), AiUsageStatus.COMPLETED,
            "anthropic", "shared", "shared", 20, 0L, AiTokenUsage.ZERO);
        insert(3, MONTH_START, settlement, AiUsageStatus.UNUSABLE,
            "openai", "requested", "shared", 40, 29L, decemberTokens);
        insert(4, MONTH_START, settlement, AiUsageStatus.COMPLETED,
            "openai", "requested", "shared", 100, 97L, novemberTokens);
        insert(5, MONTH_START, settlement, AiUsageStatus.COMPLETED,
            "openai", "requested", "shared", 110, 99L, novemberTokens);
        jdbc.update("update operations.ai_usage_call set feature = 'product-draft' where id = 4");
        jdbc.update("update operations.ai_usage_call set owner_service = 'operations-service' where id = 5");

        var decemberZero = new Group(DECEMBER_1, "support-faq", "anthropic", "shared", "USD",
            new Tokens(0, 0, 0, 0), 0L, 0L, null, null);
        var decemberMeasured = new Group(DECEMBER_1, "support-faq", "openai", "shared", "USD",
            new Tokens(5, 7, 0, 4), 29L, 29L, null, null);
        var batch = dailyInput.readByDay(List.of(new SupportFaqDailyCostDay(NOVEMBER_30, settlement),
            new SupportFaqDailyCostDay(DECEMBER_1, afterSettlement)));

        assertThat(batch.zone()).isEqualTo(SEOUL.getId());
        assertThat(batch.groups()).containsExactly(
            new Group(NOVEMBER_30, "support-faq", "openai", "requested", "USD", null, null, null, null, 30L),
            decemberZero, decemberMeasured);
        assertThat(monthlyQuery.readSupportFaq(NOVEMBER, settlement)).containsExactly(
            monthlyResult(NOVEMBER, "openai", "requested", null, null, null, null, 30L));
        assertThat(monthlyQuery.readSupportFaq(DECEMBER, afterSettlement)).containsExactly(
            monthlyResult(DECEMBER, "anthropic", "shared", AiTokenUsage.ZERO, 0L, 0L, null, null),
            monthlyResult(DECEMBER, "openai", "shared", decemberTokens, 29L, 29L, null, null));

        var refreshed = dailyInput.readByDay(List.of(new SupportFaqDailyCostDay(NOVEMBER_30, afterSettlement),
            new SupportFaqDailyCostDay(DECEMBER_1, afterSettlement)));
        assertThat(refreshed.groups()).containsExactly(
            new Group(NOVEMBER_30, "support-faq", "openai", "shared", "USD", new Tokens(8, 3, 2, 9), 17L, 17L, null, null),
            decemberZero, decemberMeasured);
        assertThat(monthlyQuery.readSupportFaq(NOVEMBER, afterSettlement)).containsExactly(
            monthlyResult(NOVEMBER, "openai", "shared", novemberTokens, 17L, 17L, null, null));
    }

    @Test
    void separatesMeasuredEstimatedSettledAndPendingAmountsInTheSameGroup() {
        closed(1, AiUsageStatus.COMPLETED, "shared", 101, new AiTokenUsage(5, 7, 11, 13));
        closed(2, AiUsageStatus.UNUSABLE, "shared", 37, new AiTokenUsage(1, 2, 3, 4));
        closed(3, AiUsageStatus.TIMEOUT, "shared", 31, AiTokenUsage.ZERO);
        closed(4, AiUsageStatus.ABANDONED, null, 43, AiTokenUsage.ZERO);
        closed(5, AiUsageStatus.FAILED, "shared", 0, AiTokenUsage.ZERO);
        closed(6, AiUsageStatus.NOT_SENT, "shared", 0, AiTokenUsage.ZERO);
        insert(7, MONTH_START, null, AiUsageStatus.PENDING, "openai", "shared", null, 59, null, AiTokenUsage.ZERO);

        assertThat(query.readSupportFaq(DECEMBER_1, DECEMBER_2, AS_OF)).containsExactly(
            result(DECEMBER_1, "openai", "shared", new AiTokenUsage(6, 9, 14, 17), 212L, 138L, 74L, 59L));
    }

    @Test
    void filtersByBothFeatureAndOwnerAndKeepsUnrecordedProviderSeparateFromZeroCost() {
        Instant settledAt = MONTH_START.plusSeconds(1);
        insert(1, MONTH_START, settledAt, AiUsageStatus.FAILED, null, "shared", null, 12, 0L, AiTokenUsage.ZERO);
        insert(2, MONTH_START, null, AiUsageStatus.PENDING, "openai", "shared", null, 0, null, AiTokenUsage.ZERO);
        for (long id : new long[]{3, 4, 5}) {
            insert(id, MONTH_START, settledAt, AiUsageStatus.COMPLETED, "openai", "shared", "shared", 9, 7L, new AiTokenUsage(1, 1, 1, 1));
        }
        jdbc.update("update operations.ai_usage_call set feature = 'product-draft' where id = 3");
        jdbc.update("update operations.ai_usage_call set owner_service = 'operations-service' where id = 4");
        jdbc.update("update operations.ai_usage_call set owner_service = null where id = 5");

        assertThat(query.readSupportFaq(DECEMBER_1, DECEMBER_2, AS_OF)).containsExactly(
            result(DECEMBER_1, null, "shared", null, 0L, null, null, null),
            result(DECEMBER_1, "openai", "shared", null, null, null, null, 0L));
    }

    @Test
    void returnsNoSyntheticGroupsForEmptyOrUnobservedDates() {
        insert(1, MONTH_START, null, AiUsageStatus.PENDING, "openai", "shared", null, 10, null, AiTokenUsage.ZERO);

        assertThat(query.readSupportFaq(DECEMBER_1, DECEMBER_2, MONTH_START)).isEmpty();
        assertThat(query.readSupportFaq(NOVEMBER_30, DECEMBER_1, AS_OF)).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> query.readSupportFaq(DECEMBER_1, DECEMBER_1, AS_OF));
    }

    @Test
    void appliesTheConfiguredBudgetZoneAcrossAShortLocalDay() {
        doReturn(new AiUsageProperties.Budget(null, ZoneId.of("America/New_York"), "0.8", List.of())).when(properties).budget();
        LocalDate march8 = LocalDate.of(2026, 3, 8);
        Instant startsAt = Instant.parse("2026-03-08T05:00:00Z");
        Instant endsAt = Instant.parse("2026-03-09T04:00:00Z");
        insert(1, startsAt.minus(1, ChronoUnit.MICROS), null, AiUsageStatus.PENDING, "openai", "shared", null, 11, null, AiTokenUsage.ZERO);
        insert(2, startsAt, null, AiUsageStatus.PENDING, "openai", "shared", null, 13, null, AiTokenUsage.ZERO);
        insert(3, endsAt.minus(1, ChronoUnit.MICROS), null, AiUsageStatus.PENDING, "openai", "shared", null, 17, null, AiTokenUsage.ZERO);
        insert(4, endsAt, null, AiUsageStatus.PENDING, "openai", "shared", null, 19, null, AiTokenUsage.ZERO);

        assertThat(query.readSupportFaq(march8, march8.plusDays(1), endsAt.plusSeconds(1))).containsExactly(
            result(march8, "openai", "shared", null, null, null, null, 30L));
    }

    @Test
    void failsRatherThanWrappingAnOverflowedCostTotal() {
        closed(1, AiUsageStatus.TIMEOUT, "shared", Long.MAX_VALUE, AiTokenUsage.ZERO);
        closed(2, AiUsageStatus.TIMEOUT, "shared", 1, AiTokenUsage.ZERO);

        assertThatThrownBy(() -> query.readSupportFaq(DECEMBER_1, DECEMBER_2, AS_OF)).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void usesTheStoredReservationMonthAcrossTimeZoneChangesAndLateSettlement() {
        Instant calledInSeoulDecember = MONTH_START.plusSeconds(3600);
        Instant lateSettlement = MONTH_START.plusSeconds(7200);
        Instant calledInSeoulNovember = MONTH_START.minus(1, ChronoUnit.MICROS);
        var usage = new AiTokenUsage(8, 3, 2, 9);

        insert(1, calledInSeoulNovember, lateSettlement, AiUsageStatus.COMPLETED, "openai", "requested", "answered", 80, 70L, usage);
        insert(2, calledInSeoulDecember, lateSettlement, AiUsageStatus.COMPLETED, "openai", "requested", "answered", 70, 60L, usage,
            LOS_ANGELES);
        insert(3, calledInSeoulDecember, lateSettlement, AiUsageStatus.COMPLETED, "openai", "requested", "answered", 50, 40L, usage);
        insert(4, lateSettlement, null, AiUsageStatus.PENDING, "openai", "new-call", null, 0, null, AiTokenUsage.ZERO, LOS_ANGELES);

        var pending = monthlyResult(NOVEMBER, "openai", "requested", null, null, null, null, 150L);
        assertThat(monthlyQuery.readSupportFaq(NOVEMBER, lateSettlement.minusNanos(100))).containsExactly(pending);
        assertThat(monthlyQuery.readSupportFaq(NOVEMBER, lateSettlement)).containsExactly(pending);

        Instant afterSettlement = lateSettlement.plusNanos(100);
        assertThat(monthlyQuery.readSupportFaq(NOVEMBER, afterSettlement)).containsExactly(
            monthlyResult(NOVEMBER, "openai", "answered", new AiTokenUsage(16, 6, 4, 18), 130L, 130L, null, null),
            monthlyResult(NOVEMBER, "openai", "new-call", null, null, null, null, 0L));
        assertThat(monthlyQuery.readSupportFaq(DECEMBER, afterSettlement)).containsExactly(
            monthlyResult(DECEMBER, "openai", "answered", usage, 40L, 40L, null, null));

        assertThat(query.readSupportFaq(DECEMBER_1, DECEMBER_2, afterSettlement)).containsExactly(
            result(DECEMBER_1, "openai", "answered", new AiTokenUsage(16, 6, 4, 18), 100L, 100L, null, null),
            result(DECEMBER_1, "openai", "new-call", null, null, null, null, 0L));
    }

    @Test
    void combinesMultipleCallDaysAndKeepsMonthlyCostClassificationsSeparate() {
        closed(1, AiUsageStatus.COMPLETED, "shared", 101, new AiTokenUsage(5, 7, 11, 13));
        insert(2, NEXT_DAY_START, NEXT_DAY_START.plusSeconds(1), AiUsageStatus.UNUSABLE, "openai", "requested", "shared", 40, 37L,
            new AiTokenUsage(1, 2, 3, 4));
        closed(3, AiUsageStatus.TIMEOUT, "shared", 31, AiTokenUsage.ZERO);
        closed(4, AiUsageStatus.ABANDONED, null, 43, AiTokenUsage.ZERO);
        closed(5, AiUsageStatus.NOT_SENT, "shared", 0, AiTokenUsage.ZERO);
        insert(6, MONTH_START, null, AiUsageStatus.PENDING, "openai", "shared", null, 59, null, AiTokenUsage.ZERO);

        assertThat(monthlyQuery.readSupportFaq(DECEMBER, NEXT_DAY_START.plusSeconds(2))).containsExactly(
            monthlyResult(DECEMBER, "openai", "shared", new AiTokenUsage(6, 9, 14, 17), 212L, 138L, 74L, 59L));
    }

    @Test
    void scopesMonthlyUsageByFeatureAndOwnerAndDistinguishesStoredZeroFromMissing() {
        Instant settledAt = MONTH_START.plusSeconds(1);
        insert(1, MONTH_START, settledAt, AiUsageStatus.FAILED, null, "shared", null, 12, 0L, AiTokenUsage.ZERO);
        closed(2, AiUsageStatus.COMPLETED, "shared", 0, AiTokenUsage.ZERO);
        for (long id : new long[]{3, 4, 5}) {
            closed(id, AiUsageStatus.COMPLETED, "shared", 7, new AiTokenUsage(1, 1, 1, 1));
        }
        jdbc.update("update operations.ai_usage_call set feature = 'product-draft' where id = 3");
        jdbc.update("update operations.ai_usage_call set owner_service = 'operations-service' where id = 4");
        jdbc.update("update operations.ai_usage_call set owner_service = null where id = 5");

        assertThat(monthlyQuery.readSupportFaq(DECEMBER, AS_OF)).containsExactly(
            monthlyResult(DECEMBER, null, "shared", null, 0L, null, null, null),
            monthlyResult(DECEMBER, "openai", "shared", AiTokenUsage.ZERO, 0L, 0L, null, null));
        assertThat(monthlyQuery.readSupportFaq(DECEMBER, MONTH_START)).isEmpty();
        assertThat(monthlyQuery.readSupportFaq(NOVEMBER, AS_OF)).isEmpty();

        jdbc.update("delete from operations.ai_usage_call where id in (1, 2)");
        assertThat(monthlyQuery.readSupportFaq(DECEMBER, AS_OF)).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> monthlyQuery.readSupportFaq(YearMonth.of(10000, 1), AS_OF));
    }

    @Test
    void overviewKeepsTheCostCutoffSeparateFromCurrentOverallBudget() {
        Instant closedAt = MONTH_START.plusSeconds(1);
        var usage = new AiTokenUsage(8, 3, 2, 9);
        insert(1, MONTH_START.minus(1, ChronoUnit.MICROS), closedAt, AiUsageStatus.COMPLETED, "openai", "requested", "previous", 9, 5L, usage);
        insert(2, MONTH_START, closedAt, AiUsageStatus.COMPLETED, "openai", "requested", "answered", 80, 70L, usage);
        insert(3, MONTH_START, closedAt, AiUsageStatus.TIMEOUT, "openai", "answered", "answered", 30, 30L, AiTokenUsage.ZERO);
        insert(4, MONTH_START, AS_OF, AiUsageStatus.COMPLETED, null, "queued", "resolved-later", 90, 60L, usage);
        insert(5, MONTH_START, closedAt, AiUsageStatus.FAILED, null, "zero", null, 12, 0L, AiTokenUsage.ZERO);
        insert(6, MONTH_START, closedAt, AiUsageStatus.COMPLETED, "openai", "requested", "other-feature", 160, 140L, usage);
        insert(7, MONTH_START, null, AiUsageStatus.PENDING, "openai", "other-feature", null, 100, null, AiTokenUsage.ZERO);
        jdbc.update("update operations.ai_usage_call set feature = 'product-draft', owner_service = 'operations-service' where id in (6, 7)");
        insertBudget(1, DECEMBER, 300L, 400L, 1_000L, 5);

        var result = overview.readSupportFaq(NOVEMBER_30, DECEMBER_2, DECEMBER, AS_OF);
        var costs = result.supportFaqCosts();
        var queued = new ModelCost("support-faq", null, "queued", "USD", null, null, null, null, 90L);
        var zero = new ModelCost("support-faq", null, "zero", "USD", null, 0L, null, null, null);
        var answered = new ModelCost("support-faq", "openai", "answered", "USD", usage, 100L, 70L, 30L, null);
        var previous = new ModelCost("support-faq", "openai", "previous", "USD", usage, 5L, 5L, null, null);

        assertThat(costs.dailyFrom()).isEqualTo(NOVEMBER_30);
        assertThat(costs.dailyTo()).isEqualTo(DECEMBER_2);
        assertThat(costs.reservationMonth()).isEqualTo(DECEMBER);
        assertThat(costs.asOf()).isEqualTo(AS_OF);
        assertThat(costs.dailyCosts()).containsExactly(new DailyCost(NOVEMBER_30, previous), new DailyCost(DECEMBER_1, queued),
            new DailyCost(DECEMBER_1, zero), new DailyCost(DECEMBER_1, answered));
        assertThat(costs.monthlyCosts()).containsExactly(queued, zero, answered);
        var budget = result.currentOverallMonthlyBudget().orElseThrow();
        assertThat(budget).isEqualTo(new AiUsageMonthlyBudget(DECEMBER, 300L, 1_000L, 400L));
        assertThat(budget.costCurrency()).isEqualTo("USD");
        assertThat(budget.settledUsageRatio()).isEqualByComparingTo("0.3");
    }

    @Test
    void overviewKeepsAnUnobservedLedgerAndMonthlyBudgetAbsenceIndependent() {
        var empty = overview.readSupportFaq(DECEMBER_1, DECEMBER_2, DECEMBER, AS_OF);
        assertThat(empty.supportFaqCosts().dailyCosts()).isEmpty();
        assertThat(empty.supportFaqCosts().monthlyCosts()).isEmpty();
        assertThat(empty.currentOverallMonthlyBudget()).isEmpty();

        insertBudget(1, DECEMBER, 0L, 0L, 0L, 0);
        var budgetOnly = overview.readSupportFaq(DECEMBER_1, DECEMBER_2, DECEMBER, AS_OF);
        assertThat(budgetOnly.supportFaqCosts().dailyCosts()).isEmpty();
        assertThat(budgetOnly.supportFaqCosts().monthlyCosts()).isEmpty();
        assertThat(budgetOnly.currentOverallMonthlyBudget()).contains(new AiUsageMonthlyBudget(DECEMBER, 0L, 0L, 0L));
        assertThat(budgetOnly.currentOverallMonthlyBudget().orElseThrow().settledUsageRatio()).isNull();

        jdbc.update("delete from operations.ai_usage_month");
        closed(1, AiUsageStatus.FAILED, "shared", 0, AiTokenUsage.ZERO);
        var costOnly = overview.readSupportFaq(DECEMBER_1, DECEMBER_2, DECEMBER, AS_OF);
        var zero = new ModelCost("support-faq", "openai", "shared", "USD", null, 0L, null, null, null);
        assertThat(costOnly.supportFaqCosts().dailyCosts()).containsExactly(new DailyCost(DECEMBER_1, zero));
        assertThat(costOnly.supportFaqCosts().monthlyCosts()).containsExactly(zero);
        assertThat(costOnly.currentOverallMonthlyBudget()).isEmpty();
    }

    @Test
    void overviewSharesOneSnapshotWithACommitBetweenDailyAndMonthlyReads() {
        var usage = new AiTokenUsage(8, 3, 2, 9);
        closed(1, AiUsageStatus.COMPLETED, "shared", 50, usage);
        insertBudget(1, DECEMBER, 50L, 50L, 1_000L, 1);
        var write = new TransactionTemplate(transactions);
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        // 실제 일별 SELECT를 끝내고 보존 삭제와 예산 변경을 독립 트랜잭션에서 커밋한다.
        doAnswer(invocation -> {
            Object dailyCosts = invocation.callRealMethod();
            write.executeWithoutResult(status -> {
                jdbc.update("delete from operations.ai_usage_call where id = 1");
                jdbc.update("update operations.ai_usage_month set settled_micros = 80, reserved_micros = 80 where id = 1");
            });
            return dailyCosts;
        }).when(costAdapter).readSupportFaq(DECEMBER_1, DECEMBER_2, AS_OF);

        var caller = new TransactionTemplate(transactions);
        caller.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var observed = caller.execute(status -> overview.readSupportFaq(DECEMBER_1, DECEMBER_2, DECEMBER, AS_OF));
        var cost = new ModelCost("support-faq", "openai", "shared", "USD", usage, 50L, 50L, null, null);
        assertThat(observed.supportFaqCosts().dailyCosts()).containsExactly(new DailyCost(DECEMBER_1, cost));
        assertThat(observed.supportFaqCosts().monthlyCosts()).containsExactly(cost);
        assertThat(observed.currentOverallMonthlyBudget()).contains(new AiUsageMonthlyBudget(DECEMBER, 50L, 1_000L, 50L));

        assertThat(monthlyQuery.readSupportFaq(DECEMBER, AS_OF)).isEmpty();
        assertThat(jdbc.queryForObject("select settled_micros from operations.ai_usage_month where id = 1", Long.class)).isEqualTo(80L);
    }

    private void insertBudget(long id, YearMonth period, long settled, long reserved, long limit, int calls) {
        jdbc.update("""
            insert into operations.ai_usage_month
                (id, created_at, updated_at, period, cost_currency, settled_micros, reserved_micros, limit_micros_snapshot, call_count, version)
            values (?, ?, ?, ?, 'USD', ?, ?, ?, ?, 0)
            """, id, Timestamp.from(MONTH_START), Timestamp.from(AS_OF.plusSeconds(1)), period.toString(), settled, reserved, limit, calls);
    }

    private static AiUsageMonthlyCostQueryResult monthlyResult(YearMonth period, String provider, String model, AiTokenUsage tokens,
                                                              Long settled, Long measured, Long estimated, Long pending) {
        return new AiUsageMonthlyCostQueryResult(period, "support-faq", provider, model, "USD", tokens, settled, measured, estimated, pending);
    }

    private static AiUsageDailyCostQueryResult result(LocalDate date, String provider, String model, AiTokenUsage tokens,
                                                     Long settled, Long measured, Long estimated, Long pending) {
        return new AiUsageDailyCostQueryResult(date, "support-faq", provider, model, "USD", tokens, settled, measured, estimated, pending);
    }

    private void closed(long id, AiUsageStatus status, String model, long cost, AiTokenUsage usage) {
        insert(id, MONTH_START, MONTH_START.plusSeconds(1), status, "openai", "shared", model, cost, cost, usage);
    }

    private void insert(long id, Instant calledAt, Instant settledAt, AiUsageStatus status, String provider, String requestedModel,
                        String model, long estimate, Long cost, AiTokenUsage tokens) {
        insert(id, calledAt, settledAt, status, provider, requestedModel, model, estimate, cost, tokens, SEOUL);
    }

    private void insert(long id, Instant calledAt, Instant settledAt, AiUsageStatus status, String provider, String requestedModel,
                        String model, long estimate, Long cost, AiTokenUsage tokens, ZoneId reservationZone) {
        Timestamp called = Timestamp.from(calledAt);
        Timestamp settled = settledAt == null ? null : Timestamp.from(settledAt);
        String period = AiBudgetPeriod.of(calledAt, reservationZone).value();
        jdbc.update("""
            insert into operations.ai_usage_call
                (id, created_at, updated_at, called_at, settled_at, period, feature, owner_service, provider, requested_model,
                 model, status, cost_currency, estimate_cost_micros, cost_micros, input_tokens, output_tokens, cache_creation_input_tokens,
                 cache_read_input_tokens, structured, image_count, input_chars)
            values (?, ?, ?, ?, ?, ?, 'support-faq', 'support-service', ?, ?, ?, ?, 'USD', ?, ?, ?, ?, ?, ?, false, 0, 0)
            """, id, called, settled == null ? called : settled, called, settled, period, provider, requestedModel, model, status.name(),
            estimate, cost, tokens.inputTokens(), tokens.outputTokens(), tokens.cacheCreationInputTokens(), tokens.cacheReadInputTokens());
    }
}
