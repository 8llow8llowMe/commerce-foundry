package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.ALREADY_REGISTERED;
import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.BUSY;
import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.REGISTERED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.job.application.port.out.JobPlannerLockPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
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
    "operations.sales-report.zone=Asia/Seoul"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SalesReportTriggerPostgresTest {

    private static final String TYPE = SalesReportJobProcessor.TYPE;
    // 서울에서 월요일과 월초가 동시에 시작되는 자정이다.
    private static final Instant BOUNDARY = Instant.parse("2026-05-31T15:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private SalesReportTriggerUseCase trigger;
    @Autowired private SalesReportJobProcessor worker;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobPlannerLockPort plannerLock;
    @Autowired private TransactionTemplate transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;
    @Autowired private ObjectMapper mapper;

    @ParameterizedTest
    @CsvSource({
        "DAILY, 2026-05-30, 2026-05-30, 2026-05-31, 2026-05-31",
        "WEEKLY, 2026-05-18, 2026-05-24, 2026-05-25, 2026-05-31",
        "MONTHLY, 2026-04-01, 2026-04-30, 2026-05-01, 2026-05-31"
    })
    void sendsTheFinishedPeriodAtTheReferenceInstantToTheWorker(
        SalesReportPeriod.Type periodType, LocalDate beforeStart, LocalDate beforeEnd, LocalDate atStart, LocalDate atEnd
    ) {
        assertThat(trigger.trigger(BOUNDARY.minusNanos(1), periodType)).isEqualTo(REGISTERED);
        assertWorkerPeriod(periodType, beforeStart, beforeEnd);

        assertThat(trigger.trigger(BOUNDARY, periodType)).isEqualTo(REGISTERED);
        assertWorkerPeriod(periodType, atStart, atEnd);
    }

    @Test
    void retriesAContendedTriggerAndDoesNotRegisterTheSamePeriodAfterCompletion() throws Exception {
        var periodType = SalesReportPeriod.Type.DAILY;
        Instant reference = Instant.parse("2026-10-07T00:00:00Z");
        LocalDate reportDate = LocalDate.of(2026, 10, 6);
        String key = key(periodType, reportDate);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var thread = Executors.newSingleThreadExecutor()) {
            var held = thread.submit(() -> plannerLock.runLocked(() -> {
                entered.countDown();
                await(release);
                return true;
            }));
            try {
                await(entered);
                assertThat(trigger.trigger(reference, periodType)).isEqualTo(BUSY);
                assertThat(jobCount(key)).isZero();
            } finally {
                release.countDown();
            }
            assertThat(held.get(10, TimeUnit.SECONDS)).contains(true);
        }

        assertThat(trigger.trigger(reference, periodType)).isEqualTo(REGISTERED);
        assertThat(trigger.trigger(reference.plusSeconds(60), periodType)).isEqualTo(ALREADY_REGISTERED);
        Job job = jobs.findActiveByDedupKey(TYPE, key).orElseThrow();
        transactions.executeWithoutResult(status -> {
            Instant claimAt = job.scheduledAt();
            jobs.update(job.claim("synthetic-report-worker", claimAt, Duration.ofMinutes(1)).succeed("{}", claimAt));
        });

        assertThat(jobs.findActiveByDedupKey(TYPE, key)).isEmpty();
        assertThat(trigger.trigger(reference.plusSeconds(120), periodType)).isEqualTo(ALREADY_REGISTERED);
        assertThat(jobCount(key)).isOne();
        assertOneDispatch(job.id());
    }

    @Test
    void doesNotQueueAPeriodThatIsUnfinishedAtTheActualStoreDate() {
        Instant future = clock.instant().plus(Duration.ofDays(3));
        var periodType = SalesReportPeriod.Type.DAILY;

        assertThatThrownBy(() -> trigger.trigger(future, periodType))
            .isInstanceOfSatisfying(SalesReportException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(SalesReportErrorCode.PERIOD_NOT_FINISHED));

        LocalDate futureStart = future.atZone(ZoneId.of("Asia/Seoul")).toLocalDate().minusDays(1);
        assertThat(jobCount(key(periodType, futureStart))).isZero();
    }

    @Test
    void rejectsAnOuterTransactionThatCouldOutliveThePlannerLock() {
        var type = SalesReportPeriod.Type.DAILY;
        Instant reference = Instant.parse("2026-10-09T00:00:00Z");

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> trigger.trigger(reference, type)))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(jobCount(key(type, LocalDate.of(2026, 10, 8)))).isZero();
    }

    private void assertWorkerPeriod(SalesReportPeriod.Type type, LocalDate start, LocalDate end) {
        Job job = jobs.findActiveByDedupKey(TYPE, key(type, start)).orElseThrow();
        assertThat(job.requestedByMemberId()).isNull();
        assertThat(mapper.readTree(job.payloadJson())).isEqualTo(mapper.createObjectNode()
            .put("period", type.name()).put("date", start.toString()));

        // 훨씬 늦게 실행해도 worker가 저장된 date로 같은 기간을 읽는다.
        var parsed = worker.parse(job.payloadJson(), end.plusDays(40));
        assertThat(parsed.period()).isEqualTo(new SalesReportPeriod(type, start, end));
        assertThat(parsed.source()).isEqualTo(SalesReport.Source.SCHEDULED);
        assertOneDispatch(job.id());
    }

    private static String key(SalesReportPeriod.Type type, LocalDate date) {
        return "sales-report:scheduled:" + type.name() + ":" + date;
    }

    private int jobCount(String key) {
        return jdbc.queryForObject("select count(*) from operations.job where type = ? and dedup_key = ?", Integer.class, TYPE, key);
    }

    private void assertOneDispatch(long jobId) {
        assertThat(jdbc.queryForObject("select count(*) from operations.outbox where event_type = ? and aggregate_id = ?",
            Integer.class, JobRunMessage.EVENT_TYPE, Long.toString(jobId))).isOne();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
