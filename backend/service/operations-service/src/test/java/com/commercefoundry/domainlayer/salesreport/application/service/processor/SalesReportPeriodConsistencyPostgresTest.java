package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobLeaseProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.planner.enabled=false",
    "operations.jobs.lease-sweep.initial-delay=1h",
    "commerce.messaging.enabled=false",
    "operations.sales-report.enabled=true",
    "operations.sales-report.daily-trend-enabled=true",
    "operations.sales-report.ai-summary-enabled=false",
    "operations.sales-report.zone=Asia/Seoul"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SalesReportPeriodConsistencyPostgresTest {

    private static final String TYPE = SalesReportJobProcessor.TYPE;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Duration LEASE = Duration.ofSeconds(5);
    private static final long WAIT_SECONDS = 15;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MutableClock clock;
    @Autowired private SalesDailyReportWriteProcessor writer;
    @Autowired private SalesReportJobProcessor worker;
    @Autowired private SalesReportStoreProcessor store;
    @Autowired private SnowflakeIdGenerator ids;
    @Autowired private JobRegistrationProcessor registration;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobClaimProcessor claims;
    @Autowired private JobLeaseProcessor leases;
    @Autowired private JobRunProcessor results;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private NotificationRecipientPort recipients;

    @BeforeEach
    void clearDailySummaryFixtures() {
        jdbc.update("delete from operations.sales_daily_summary");
    }

    @ParameterizedTest
    @CsvSource({
        "DAILY,   2028-02-29T15:00:00Z, 2028-02-29, 2028-02-29, 2028-02-28, 2028-02-28",
        "MONTHLY, 2024-02-29T15:00:00Z, 2024-02-01, 2024-02-29, 2024-01-01, 2024-01-31",
        "MONTHLY, 2026-12-31T15:00:00Z, 2026-12-01, 2026-12-31, 2026-11-01, 2026-11-30",
        "MONTHLY, 2027-01-31T14:59:59Z, 2026-12-01, 2026-12-31, 2026-11-01, 2026-11-30",
        "MONTHLY, 2027-01-31T15:00:00Z, 2027-01-01, 2027-01-31, 2026-12-01, 2026-12-31"
    })
    void savesClosedStoreCalendarPeriodsWithTheirExactPreviousBounds(
        SalesReportPeriod.Type type, Instant reference, LocalDate start, LocalDate end, LocalDate previousStart, LocalDate previousEnd
    ) {
        clock.now = reference;
        boolean spansSeveralDays = !start.equals(end);
        int firstNet = spansSeveralDays ? 19 : 0;
        var points = mapper.createArrayNode();
        writeDay(start, firstNet);
        points.addObject().put("date", start.toString()).put("netAmount", firstNet);
        writeDay(previousStart, 30);
        if (spansSeveralDays) {
            writeDay(end, 0);
            points.addObject().put("date", end.toString()).put("netAmount", 0);
            writeDay(previousEnd, 70);
        }
        writeDay(previousStart.minusDays(1), 101);
        writeDay(end.plusDays(1), 202);

        Job job = register("{\"period\":\"%s\"}".formatted(type), "test:calendar:" + reference, null);
        var report = store.findForJobResult(job.id(), worker.execute(execution(claim(job, "calendar"))).resultJson()).orElseThrow();
        assertThat(report.definitionVersion()).isEqualTo(SalesReport.DEFINITION_VERSION);
        assertThat(report.period()).isEqualTo(new SalesReportPeriod(type, start, end));
        var content = mapper.readTree(report.resultJson());
        assertThat(content.path("zone").asString()).isEqualTo(SEOUL.getId());
        assertThat(content.path("previousStartDate").asString()).isEqualTo(previousStart.toString());
        assertThat(content.path("previousEndDate").asString()).isEqualTo(previousEnd.toString());
        var datesWithoutRows = start.datesUntil(end.plusDays(1)).filter(date -> !date.equals(start) && !date.equals(end))
            .map(LocalDate::toString).toList();
        assertThat(content.path("missingDates")).isEqualTo(mapper.valueToTree(datesWithoutRows));
        assertThat(content.path("currencies")).singleElement().satisfies(krw -> {
            assertThat(krw.path("currency").asString()).isEqualTo("KRW");
            assertThat(krw.path("dailyNetSales")).isEqualTo(points);
            assertThat(krw.path("totals").path("netAmount").asLong()).isEqualTo(firstNet);
            assertThat(krw.path("comparison").path("previousNetAmount").asLong()).isEqualTo(spansSeveralDays ? 100 : 30);
        });
    }

    @Test
    void keepsTheCommittedWinningV2PointerWhenTheExpiredV1AttemptSavesLater() throws Exception {
        clock.now = Instant.parse("2026-09-13T00:00:00Z");
        LocalDate date = LocalDate.of(2026, 9, 12);
        writeDay(date, 11);
        Job first = claim(register("""
            {"period":"DAILY","date":"2026-09-12","source":"REQUESTED"}
            """, "test:manual-late-result", 7L), "first");
        var legacy = new SalesReportJobProcessor(new SalesReportProperties(true, SEOUL, 1, false), store, ids, mapper, clock);
        var beforeSave = new CountDownLatch(1);
        var releaseSave = new CountDownLatch(1);
        JobExecution firstExecution = execution(first);
        doAnswer(ignored -> {
            beforeSave.countDown();
            assertThat(releaseSave.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("release of the expired attempt").isTrue();
            return null;
        }).when(firstExecution).checkpoint(eq(80), anyString());

        JobOutcome winning;
        SalesReport winningSnapshot;
        JobOutcome late;
        var executor = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());
        try {
            var stale = executor.submit(() -> legacy.execute(firstExecution));
            try {
                assertThat(beforeSave.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("first attempt reached the last checkpoint").isTrue();
                clock.now = clock.instant().plus(LEASE).plusSeconds(1);
                assertThat(leases.expire(first.id())).isTrue();
                Job second = claim(jobs.findById(first.id()).orElseThrow(), "second");
                assertThat(second.attempt()).isEqualTo(2);
                writeDay(date, 35);
                winning = worker.execute(execution(second));
                winningSnapshot = store.findForJobResult(second.id(), winning.resultJson()).orElseThrow();
                commitAndCheckVisibility(second, winning);
                assertThat(jobs.findSucceededResultJson(second.id(), TYPE)).contains(winning.resultJson());
            } finally {
                releaseSave.countDown();
            }
            late = stale.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        var expiredSnapshot = store.findForJobResult(first.id(), late.resultJson()).orElseThrow();
        assertThat(expiredSnapshot.id()).isGreaterThan(winningSnapshot.id());
        assertThat(expiredSnapshot.definitionVersion()).isEqualTo(SalesReport.LEGACY_DEFINITION_VERSION);
        var expiredSection = mapper.readTree(expiredSnapshot.resultJson()).path("currencies").get(0);
        assertThat(expiredSection.path("totals").path("netAmount").asLong()).isEqualTo(11);
        assertThat(expiredSection.has("dailyNetSales")).isFalse();
        assertThat(results.succeed(first.id(), first.workerId(), first.attempt(), late.resultJson())).isFalse();

        var committed = jobs.findSucceededResultJson(first.id(), TYPE);
        assertThat(committed).contains(winning.resultJson());
        assertThat(committed.flatMap(json -> store.findForJobResult(first.id(), json))).contains(winningSnapshot);
        assertThat(winningSnapshot.definitionVersion()).isEqualTo(SalesReport.DEFINITION_VERSION);
        var winningSection = mapper.readTree(winningSnapshot.resultJson()).path("currencies").get(0);
        assertThat(winningSection.path("totals").path("netAmount").asLong()).isEqualTo(35);
        assertThat(winningSection.path("dailyNetSales")).isEqualTo(mapper.readTree("[{\"date\":\"2026-09-12\",\"netAmount\":35}]"));
        verifyNoInteractions(recipients);
    }

    private void commitAndCheckVisibility(Job job, JobOutcome outcome) {
        var independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.setReadOnly(true);
        transactions.executeWithoutResult(status -> {
            assertThat(results.succeed(job.id(), job.workerId(), job.attempt(), outcome.resultJson())).isTrue();
            var beforeCommit = independent.execute(ignored -> jobs.findSucceededResultJson(job.id(), TYPE));
            assertThat(beforeCommit).isEmpty();
        });
    }

    private void writeDay(LocalDate date, long net) {
        var row = new SalesDailyReport.Summary("KRW", "DOMESTIC", 1, 300, 0, 300, 300 - net, net, 0, 0);
        writer.replace(new SalesDailyReport(date, "v1", false, clock.instant(), List.of(row), List.of(), List.of()));
    }

    private Job register(String payload, String key, Long requester) {
        return registration.register(new JobRequest(TYPE, payload, key, requester, 0, null)).job();
    }

    private Job claim(Job job, String workerId) {
        var claim = claims.claim(job.id(), job.attempt(), job.type(), workerId, LEASE);
        assertThat(claim.outcome()).isEqualTo(JobClaimProcessor.ClaimResult.Outcome.CLAIMED);
        return claim.job();
    }

    private static JobExecution execution(Job job) {
        JobExecution execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(job.id());
        when(execution.payloadJson()).thenReturn(job.payloadJson());
        return execution;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean @Primary
        MutableClock periodTestClock() {
            return new MutableClock();
        }
    }

    static class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-09-13T00:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
