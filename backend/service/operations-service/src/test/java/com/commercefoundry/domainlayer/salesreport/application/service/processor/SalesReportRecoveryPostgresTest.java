package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.ALREADY_REGISTERED;
import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.REGISTERED;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobLeaseProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.planner.enabled=false",
    "commerce.messaging.enabled=false",
    "operations.sales-report.enabled=true",
    "operations.sales-report.ai-summary-enabled=false",
    "operations.sales-report.zone=Asia/Seoul"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SalesReportRecoveryPostgresTest {

    private static final String TYPE = SalesReportJobProcessor.TYPE;
    private static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-11-01T14:59:50Z");
    private static final LocalDate OCTOBER_END = LocalDate.of(2026, 10, 31);
    private static final Duration LEASE = Duration.ofSeconds(5);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private SalesReportTriggerUseCase trigger;
    @Autowired private SalesReportJobProcessor worker;
    @Autowired private SalesReportStoreProcessor store;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobRegistrationProcessor registration;
    @Autowired private JobClaimProcessor claims;
    @Autowired private JobLeaseProcessor leases;
    @Autowired private JobRunProcessor results;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private NotificationRecipientPort recipients;

    @BeforeEach
    void resetClock() {
        clock.now = BEFORE_MIDNIGHT;
        when(recipients.findAllActiveAdminIds()).thenReturn(List.of(7L));
    }

    @Test
    void resumesAfterRolledBackSuccessAndMidnightWithTheOriginalSnapshotAndOneAlert() {
        Job first = claim(registerScheduled(BEFORE_MIDNIGHT, OCTOBER_END), "initial");
        var original = worker.execute(execution(first));
        long reportId = reportId(original.resultJson());
        var snapshot = store.get(reportId);
        assertThat(snapshot.startDate()).isEqualTo(OCTOBER_END);
        assertThat(mapper.readTree(original.resultJson()).path("missingDateCount").asInt()).isOne();
        assertThat(alertCount(reportId)).isZero();

        transactions.executeWithoutResult(status -> {
            assertThat(results.succeed(first.id(), first.workerId(), first.attempt(), original.resultJson())).isTrue();
            status.setRollbackOnly();
        });
        assertThat(alertCount(reportId)).isZero();
        assertThat(jobs.findById(first.id()).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);

        clock.now = BEFORE_MIDNIGHT.plusSeconds(20);
        insertSalesSummary(OCTOBER_END);
        assertThat(leases.expire(first.id())).isTrue();
        Job resumed = claim(jobs.findById(first.id()).orElseThrow(), "resumed");
        assertThat(resumed.attempt()).isEqualTo(2);
        var recovered = worker.execute(execution(resumed));

        assertThat(recovered).isEqualTo(original);
        assertThat(store.get(reportId)).isEqualTo(snapshot);
        assertThat(reportCount(first.id())).isOne();
        assertThat(alertCount(reportId)).isZero();
        assertThat(results.succeed(first.id(), first.workerId(), first.attempt(), original.resultJson())).isFalse();
        assertThat(results.succeed(resumed.id(), resumed.workerId(), resumed.attempt(), recovered.resultJson())).isTrue();
        assertThat(results.succeed(resumed.id(), resumed.workerId(), resumed.attempt(), recovered.resultJson())).isFalse();
        assertThat(alertCount(reportId)).isOne();
        assertThat(trigger.trigger(BEFORE_MIDNIGHT, DAILY)).isEqualTo(ALREADY_REGISTERED);
    }

    @Test
    void concurrentAttemptsReturnTheSameReportFromOneCommittedRow() throws Exception {
        LocalDate date = LocalDate.of(2026, 10, 28);
        Job running = claim(registerScheduled(Instant.parse("2026-10-29T00:00:00Z"), date), "overlap");
        var saveBarrier = new CyclicBarrier(2);

        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(() -> worker.execute(concurrentExecution(running, saveBarrier)));
            var second = threads.submit(() -> worker.execute(concurrentExecution(running, saveBarrier)));
            var winner = first.get(20, TimeUnit.SECONDS);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(winner);

            long reportId = reportId(winner.resultJson());
            assertThat(reportCount(running.id())).isOne();
            assertThat(alertCount(reportId)).isZero();
            assertThat(results.succeed(running.id(), running.workerId(), running.attempt(), winner.resultJson())).isTrue();
            assertThat(alertCount(reportId)).isOne();
        }
    }

    @Test
    void adoptsTheEarliestMatchingHistoricalRowAndKeepsRequestedReportsIndependent() {
        LocalDate date = LocalDate.of(2026, 10, 25);
        Job running = claim(registerScheduled(Instant.parse("2026-10-26T00:00:00Z"), date), "historical");
        LocalDate preceding = date.minusDays(1);
        var period = SalesReportPeriod.containing(DAILY, date);
        store.save(new SalesReport(701L, SalesReportPeriod.containing(DAILY, preceding), SalesReport.Source.SCHEDULED,
            running.id(), "v1", "{\"missingDates\":[]}", clock.instant()), false);
        store.save(new SalesReport(702L, period, SalesReport.Source.SCHEDULED,
            running.id(), "v1", "{\"missingDates\":[\"2026-10-25\"]}", clock.instant()), false);
        store.save(new SalesReport(703L, period, SalesReport.Source.SCHEDULED,
            running.id(), "v1", "{\"missingDates\":[]}", clock.instant()), false);

        var resumed = worker.execute(execution(running));
        assertThat(reportId(resumed.resultJson())).isEqualTo(702L);
        assertThat(mapper.readTree(resumed.resultJson()).path("missingDateCount").asInt()).isOne();
        assertThat(reportCount(running.id())).isEqualTo(3);

        String payload = "{\"period\":\"DAILY\",\"date\":\"2026-10-25\",\"source\":\"REQUESTED\"}";
        Job first = claim(registration.register(new JobRequest(TYPE, payload, "manual-1", 7L, 0, null)).job(), "manual");
        Job second = claim(registration.register(new JobRequest(TYPE, payload, "manual-2", 7L, 0, null)).job(), "manual");
        var firstResult = worker.execute(execution(first));
        var secondResult = worker.execute(execution(second));
        long firstReportId = reportId(firstResult.resultJson());
        long secondReportId = reportId(secondResult.resultJson());
        assertThat(List.of(firstReportId, secondReportId, 702L)).doesNotHaveDuplicates();
        assertThat(store.get(firstReportId).source()).isEqualTo(SalesReport.Source.REQUESTED);
        assertThat(results.succeed(first.id(), first.workerId(), first.attempt(), firstResult.resultJson())).isTrue();
        assertThat(results.succeed(second.id(), second.workerId(), second.attempt(), secondResult.resultJson())).isTrue();
        assertThat(alertCount(firstReportId) + alertCount(secondReportId)).isZero();
    }

    private Job registerScheduled(Instant reference, LocalDate date) {
        assertThat(trigger.trigger(reference, DAILY)).isEqualTo(REGISTERED);
        return jobs.findActiveByDedupKey(TYPE, "sales-report:scheduled:DAILY:" + date).orElseThrow();
    }

    private Job claim(Job job, String workerId) {
        var claim = claims.claim(job.id(), job.attempt(), TYPE, workerId, LEASE);
        assertThat(claim.outcome()).isEqualTo(JobClaimProcessor.ClaimResult.Outcome.CLAIMED);
        return claim.job();
    }

    private static JobExecution execution(Job job) {
        JobExecution execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(job.id());
        when(execution.payloadJson()).thenReturn(job.payloadJson());
        return execution;
    }

    private static JobExecution concurrentExecution(Job job, CyclicBarrier saveBarrier) {
        JobExecution execution = execution(job);
        doAnswer(ignored -> {
            saveBarrier.await(10, TimeUnit.SECONDS);
            return null;
        }).when(execution).checkpoint(80, "매출 리포트를 저장하는 중");
        return execution;
    }

    private long reportId(String result) {
        return Long.parseLong(mapper.readTree(result).path("reportId").asString());
    }

    private int reportCount(long jobId) {
        return jdbc.queryForObject("select count(*) from operations.sales_report where job_id = ?", Integer.class, jobId);
    }

    private int alertCount(long reportId) {
        return jdbc.queryForObject("select count(*) from operations.notification where kind = 'REPORT_READY' and link_path = ?",
            Integer.class, "/admin/reports/sales/" + reportId);
    }

    private void insertSalesSummary(LocalDate date) {
        jdbc.update("""
            insert into operations.sales_daily_summary (id, aggregated_at, cancellation_order_count, currency, definition_version, gross_amount,
                items_amount, net_amount, paid_order_count, refunded_amount, return_order_count, sales_date, shipping_fee_amount, shipping_scope)
            values (711, current_timestamp, 0, 'KRW', 'v1', 1000, 1000, 1000, 1, 0, 0, ?, 0, 'DOMESTIC')
            """, date);
    }

    @TestConfiguration
    static class Config {

        @Bean
        @Primary
        MutableClock recoveryClock() {
            return new MutableClock();
        }
    }

    static final class MutableClock extends Clock {

        private volatile Instant now = BEFORE_MIDNIGHT;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
