package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;

import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDailyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageMonthlyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageDailyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageMonthlyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiBudgetPeriod;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageStatus;
import com.commercefoundry.global.properties.AiUsageProperties;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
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
@Import({AiUsageCostQueryAdapter.class, AiUsageCostQueryPostgresTest.Config.class})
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
    private static final Instant MONTH_START = Instant.parse("2026-11-30T15:00:00Z");
    private static final Instant PREVIOUS_DAY_START = Instant.parse("2026-11-29T15:00:00Z");
    private static final Instant NEXT_DAY_START = Instant.parse("2026-12-01T15:00:00Z");
    private static final Instant AS_OF = MONTH_START.plusSeconds(50);

    @Autowired AiUsageDailyCostQueryPort query;
    @Autowired AiUsageMonthlyCostQueryPort monthlyQuery;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean AiUsageProperties properties;

    @TestConfiguration
    @EnableConfigurationProperties(AiUsageProperties.class)
    static class Config {
    }

    @AfterEach
    void clearLedger() {
        jdbc.update("delete from operations.ai_usage_call");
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
