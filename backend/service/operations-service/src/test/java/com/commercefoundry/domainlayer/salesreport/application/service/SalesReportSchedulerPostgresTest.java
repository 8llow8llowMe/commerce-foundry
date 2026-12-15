package com.commercefoundry.domainlayer.salesreport.application.service;

import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.ALREADY_REGISTERED;
import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.BUSY;
import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.REGISTERED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.port.out.JobPlannerLockPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentAnomalyAlertPushPort;
import com.commercefoundry.domainlayer.salesreport.adapter.in.scheduler.SalesReportScheduler;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.OrderSalesSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.PaymentApprovalSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.ProductCategoryClient;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportObservationAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportSchedulerUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportSchedulerUseCase.Outcome;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * 날짜 고정 정기 스케줄러(#220, {@code sales-report.md} §7-6)를 실제 Spring 빈 · PostgreSQL · planner 락으로 검증한다.
 * 단위 테스트({@link SalesReportSchedulerFacadeTest})는 planner 를 mock 으로 두므로, 여기서는 주기 호출이 쌓였을 때 실제 등록 행 · 발송 · 관측을 본다.
 * 주기 자동 실행은 initial-delay 를 길게 둬 막고, 매장 시각은 {@link MutableClock} 으로 옮긴다.
 */
@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.planner.enabled=false",
    "commerce.messaging.enabled=false",
    "operations.sales-report.enabled=true",
    "operations.sales-report.ai-summary-enabled=false",
    "operations.sales-report.zone=Asia/Seoul",
    "operations.sales-report.schedule.enabled=true",
    "operations.sales-report.schedule.initial-delay=1h"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SalesReportSchedulerPostgresTest {

    private static final String TYPE = SalesReportJobProcessor.TYPE;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Duration LEASE = Duration.ofSeconds(5);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private ApplicationContext context;
    @Autowired private SalesReportSchedulerUseCase scheduler;
    @Autowired private SalesReportObservationAdminUseCase observation;
    @Autowired private SalesReportJobProcessor worker;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobPlannerLockPort plannerLock;
    @Autowired private JobClaimProcessor claims;
    @Autowired private JobRunProcessor results;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @MockitoBean private NotificationRecipientPort recipients;
    @MockitoBean private PaymentAnomalyAlertPushPort readyPush;
    @MockitoBean private OrderSalesSummaryClient orders;
    @MockitoBean private PaymentApprovalSummaryClient payments;
    @MockitoBean private ProductCategoryClient categories;

    @BeforeEach
    void setUp() {
        when(recipients.findAllActiveAdminIds()).thenReturn(List.of(7L));
    }

    @Test
    void ticksAcrossTheSeoulMondayFirstRegisterEachFinishedPeriodOnceWithADatedPayload() {
        // 2026-06-01 은 서울에서 월요일이면서 1일이다. 단위 시각 전 첫 주기는 하나 앞 완료 기간을 등록한다(§7-6).
        assertThat(context.getBeansOfType(SalesReportScheduler.class)).hasSize(1);

        assertThat(tickAt("2026-06-01T06:59:59")).containsExactly(REGISTERED, REGISTERED, REGISTERED);
        assertThat(tickAt("2026-06-01T06:59:59")).containsExactly(ALREADY_REGISTERED, ALREADY_REGISTERED, ALREADY_REGISTERED);
        assertThat(tickAt("2026-06-01T07:00")).containsExactly(REGISTERED, ALREADY_REGISTERED, ALREADY_REGISTERED);
        assertThat(tickAt("2026-06-01T07:29:59")).containsExactly(ALREADY_REGISTERED, ALREADY_REGISTERED, ALREADY_REGISTERED);
        assertThat(tickAt("2026-06-01T07:30")).containsExactly(ALREADY_REGISTERED, REGISTERED, ALREADY_REGISTERED);
        assertThat(tickAt("2026-06-01T08:00")).containsExactly(ALREADY_REGISTERED, ALREADY_REGISTERED, REGISTERED);
        assertThat(tickAt("2026-06-01T23:59:59")).containsExactly(ALREADY_REGISTERED, ALREADY_REGISTERED, ALREADY_REGISTERED);

        assertDatedJob(SalesReportPeriod.Type.DAILY, "2026-05-30");
        assertDatedJob(SalesReportPeriod.Type.DAILY, "2026-05-31");
        assertDatedJob(SalesReportPeriod.Type.WEEKLY, "2026-05-18");
        assertDatedJob(SalesReportPeriod.Type.WEEKLY, "2026-05-25");
        assertDatedJob(SalesReportPeriod.Type.MONTHLY, "2026-04-01");
        assertDatedJob(SalesReportPeriod.Type.MONTHLY, "2026-05-01");
        assertThat(jobCountFrom(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 6, 1))).isEqualTo(6);
    }

    @Test
    void lateStartRegistersOnlyTheLatestPeriodsAndFinishedJobsAreNotRegisteredAgain() {
        // 서울 2026-09-10(목) 09:00 에 처음 돈다 — 9/7 · 9/8 일간은 등록하지 않고 관측에서 NOT_RUN 으로 드러난다.
        List<Outcome> first = tick("2026-09-10T09:00");
        assertThat(first).extracting(Outcome::registration).containsExactly(REGISTERED, REGISTERED, REGISTERED);
        assertThat(first).extracting(Outcome::period).containsExactly(
            new SalesReportPeriod(SalesReportPeriod.Type.DAILY, LocalDate.of(2026, 9, 9), LocalDate.of(2026, 9, 9)),
            new SalesReportPeriod(SalesReportPeriod.Type.WEEKLY, LocalDate.of(2026, 8, 31), LocalDate.of(2026, 9, 6)),
            new SalesReportPeriod(SalesReportPeriod.Type.MONTHLY, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)));
        assertThat(observe(SalesReportPeriodUnit.DAILY, "2026-09-08")).isEqualTo("NOT_RUN");
        assertThat(observe(SalesReportPeriodUnit.DAILY, "2026-09-09")).isEqualTo("IN_PROGRESS");

        // 일간은 성공(일별 요약이 없어 결측일만 있는 리포트), 주간은 재시도 없는 실패로 끝낸다.
        Job daily = claim(activeJob(SalesReportPeriod.Type.DAILY, "2026-09-09"));
        var outcome = worker.execute(execution(daily));
        assertThat(results.succeed(daily.id(), daily.workerId(), daily.attempt(), outcome.resultJson())).isTrue();
        String reportId = mapper.readTree(outcome.resultJson()).path("reportId").asString();
        Job weekly = claim(activeJob(SalesReportPeriod.Type.WEEKLY, "2026-08-31"));
        assertThat(results.fail(weekly.id(), weekly.workerId(), weekly.attempt(), "SYNTHETIC_FAILURE", null, false)).isTrue();

        // 같은 날 이후 주기와 다음 날 주간 시각 전 주기 모두 끝난 기간을 다시 등록하지 않는다.
        assertThat(tickAt("2026-09-10T21:00")).containsExactly(ALREADY_REGISTERED, ALREADY_REGISTERED, ALREADY_REGISTERED);
        assertThat(tickAt("2026-09-11T06:59")).containsExactly(ALREADY_REGISTERED, ALREADY_REGISTERED, ALREADY_REGISTERED);
        assertThat(jobCount(SalesReportPeriod.Type.DAILY, "2026-09-09")).isOne();
        assertThat(jobCount(SalesReportPeriod.Type.WEEKLY, "2026-08-31")).isOne();

        var generated = observation.observe(SalesReportPeriodUnit.DAILY, LocalDate.of(2026, 9, 9));
        assertThat(generated.status().code()).isEqualTo("GENERATED");
        assertThat(generated.reportId()).isEqualTo(reportId);
        assertThat(generated.jobId()).isEqualTo(Long.toString(daily.id()));
        var failed = observation.observe(SalesReportPeriodUnit.WEEKLY, LocalDate.of(2026, 8, 31));
        assertThat(failed.status().code()).isEqualTo("FINISHED_WITHOUT_REPORT");
        assertThat(failed.jobId()).isEqualTo(Long.toString(weekly.id()));
        assertThat(readyAlertCount("/admin/reports/sales/" + reportId)).isOne();

        // 다음 날 07:00 에는 새로 끝난 9/10 일간만 등록한다.
        assertThat(tickAt("2026-09-11T07:00")).containsExactly(REGISTERED, ALREADY_REGISTERED, ALREADY_REGISTERED);
        assertDatedJob(SalesReportPeriod.Type.DAILY, "2026-09-10");
    }

    @Test
    void aContendedPlannerLockIsReportedAsBusyAndTheNextTickRegisters() throws Exception {
        // ShedLock(JdbcLockProvider)은 리스 만료를 자체 시스템 시계로 판정한다. 과거 시각으로 잡은 리스는 이미 만료돼 보이므로
        // 이 경합만 실제 시각에서 돌리고, 기대 기간은 주기 결과에서 받는다. 다른 시험의 고정 날짜(2026-06 · 09)와 겹치지 않는다.
        clock.now = Instant.now();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        int before = scheduledJobCount();
        try (var thread = Executors.newSingleThreadExecutor()) {
            var held = thread.submit(() -> plannerLock.runLocked(() -> {
                entered.countDown();
                await(release);
                return true;
            }));
            try {
                await(entered);
                assertThat(scheduler.registerDue()).extracting(Outcome::registration).containsExactly(BUSY, BUSY, BUSY);
                assertThat(scheduledJobCount()).isEqualTo(before);
            } finally {
                release.countDown();
            }
            assertThat(held.get(10, TimeUnit.SECONDS)).contains(true);
        }

        List<Outcome> next = scheduler.registerDue();
        assertThat(next).extracting(Outcome::registration).containsExactly(REGISTERED, REGISTERED, REGISTERED);
        next.forEach(outcome -> assertDatedJob(outcome.period().type(), outcome.period().startDate().toString()));
        assertThat(scheduledJobCount()).isEqualTo(before + 3);
    }

    private List<Registration> tickAt(String seoulLocalDateTime) {
        return tick(seoulLocalDateTime).stream().map(outcome -> {
            assertThat(outcome.failure()).isNull();
            return outcome.registration();
        }).toList();
    }

    private List<Outcome> tick(String seoulLocalDateTime) {
        clock.now = LocalDateTime.parse(seoulLocalDateTime).atZone(SEOUL).toInstant();
        return scheduler.registerDue();
    }

    private void assertDatedJob(SalesReportPeriod.Type type, String start) {
        assertThat(jobCount(type, start)).isOne();
        var row = jdbc.queryForMap("select id, payload_json, requested_by_member_id from operations.job where type = ? and dedup_key = ?",
            TYPE, key(type, start));
        assertThat(row.get("requested_by_member_id")).isNull();
        assertThat(mapper.readTree((String) row.get("payload_json")))
            .isEqualTo(mapper.createObjectNode().put("period", type.name()).put("date", start));
        assertThat(jdbc.queryForObject("select count(*) from operations.outbox where event_type = ? and aggregate_id = ?",
            Integer.class, JobRunMessage.EVENT_TYPE, row.get("id").toString())).isOne();
    }

    private Job activeJob(SalesReportPeriod.Type type, String start) {
        return jobs.findActiveByDedupKey(TYPE, key(type, start)).orElseThrow();
    }

    private Job claim(Job job) {
        var claim = claims.claim(job.id(), job.attempt(), job.type(), "scheduler-postgres-test", LEASE);
        assertThat(claim.outcome()).isEqualTo(JobClaimProcessor.ClaimResult.Outcome.CLAIMED);
        return claim.job();
    }

    private static JobExecution execution(Job job) {
        JobExecution execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(job.id());
        when(execution.payloadJson()).thenReturn(job.payloadJson());
        return execution;
    }

    private String observe(SalesReportPeriodUnit unit, String date) {
        return observation.observe(unit, LocalDate.parse(date)).status().code();
    }

    private static String key(SalesReportPeriod.Type type, String start) {
        return "sales-report:scheduled:" + type.name() + ":" + start;
    }

    private int jobCount(SalesReportPeriod.Type type, String start) {
        return jdbc.queryForObject("select count(*) from operations.job where type = ? and dedup_key = ?", Integer.class, TYPE, key(type, start));
    }

    private int scheduledJobCount() {
        return jdbc.queryForObject("select count(*) from operations.job where type = ? and dedup_key like 'sales-report:scheduled:%'",
            Integer.class, TYPE);
    }

    /** 시작일이 [from, to) 인 날짜 고정 정기 작업 수. 키 끝의 시작일로 센다. */
    private int jobCountFrom(LocalDate from, LocalDate to) {
        return jdbc.queryForList("select dedup_key from operations.job where type = ? and dedup_key like 'sales-report:scheduled:%'",
                String.class, TYPE).stream()
            .map(key -> LocalDate.parse(key.substring(key.lastIndexOf(':') + 1)))
            .filter(start -> !start.isBefore(from) && start.isBefore(to))
            .toList().size();
    }

    private int readyAlertCount(String linkPath) {
        return jdbc.queryForObject("select count(*) from operations.notification where kind = 'REPORT_READY' and link_path = ?",
            Integer.class, linkPath);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @TestConfiguration
    static class Config {

        @Bean
        @Primary
        MutableClock schedulerClock() {
            return new MutableClock();
        }
    }

    static final class MutableClock extends Clock {

        private volatile Instant now = Instant.parse("2026-06-01T00:00:00Z");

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
