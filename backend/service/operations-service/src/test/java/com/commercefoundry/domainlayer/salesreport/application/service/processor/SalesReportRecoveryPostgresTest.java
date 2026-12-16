package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static com.commercefoundry.domainlayer.notification.domain.model.NotificationKind.REPORT_READY;
import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.ALREADY_REGISTERED;
import static com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration.REGISTERED;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.WEEKLY;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.job.application.port.in.JobAdminUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobPlannerLockPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobLeaseProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobSchedulePlannerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentAnomalyAlertPushPort;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.Question;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.item.SalesReportAdminItem;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportObservationResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.OrderSalesSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.PaymentApprovalSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.ProductCategoryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse.Money;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.PaymentApprovalSummaryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportObservationAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import feign.Request;
import feign.RetryableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.planner.enabled=false",
    "commerce.messaging.enabled=false",
    "operations.sales-report.enabled=true",
    "operations.sales-report.daily-trend-enabled=true",
    "operations.sales-report.ai-summary-enabled=false",
    "operations.sales-report.recompute-days=1",
    "operations.sales-report.zone=Asia/Seoul"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SalesReportRecoveryPostgresTest {

    private static final String TYPE = SalesReportJobProcessor.TYPE;
    private static final String AGGREGATE = SalesDailyAggregateJobProcessor.TYPE;
    private static final String SOURCE_UNAVAILABLE = "SALES_REPORT_SOURCE_UNAVAILABLE";
    private static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-11-01T14:59:50Z");
    private static final LocalDate OCTOBER_END = LocalDate.of(2026, 10, 31);
    private static final Duration LEASE = Duration.ofSeconds(5);
    private static final Pattern DAILY_SELECT = Pattern.compile("\\bfrom operations\\.(sales_daily_\\w+)\\b.*\\.sales_date between \\? and \\?");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private SalesReportTriggerUseCase trigger;
    @Autowired private SalesReportAdminUseCase reports;
    @Autowired private JobAdminUseCase jobAdmin;
    @Autowired private AssistantSalesQuestionFacade assistant;
    @Autowired private SalesReportObservationAdminUseCase observation;
    @Autowired private SalesDailyAggregateJobProcessor aggregateWorker;
    @Autowired private SalesDailyReportWriteProcessor dailyWriter;
    @Autowired private SalesReportJobProcessor worker;
    @Autowired private SalesReportStoreProcessor store;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobRegistrationProcessor registration;
    @Autowired private JobHandlerProcessor handlers;
    @Autowired private JobPlannerLockPort plannerLock;
    @Autowired private JobProperties jobProperties;
    @Autowired private JobClaimProcessor claims;
    @Autowired private JobLeaseProcessor leases;
    @Autowired private JobRunProcessor results;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @Autowired private TransactionTemplate transactions;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private SalesReportSqlObserver sqlObserver;
    @MockitoBean private NotificationRecipientPort recipients;
    @MockitoBean private PaymentAnomalyAlertPushPort readyPush;
    @MockitoBean private OrderSalesSummaryClient orders;
    @MockitoBean private PaymentApprovalSummaryClient payments;
    @MockitoBean private ProductCategoryClient categories;

    @BeforeEach
    void resetClock() {
        clock.now = BEFORE_MIDNIGHT;
        when(recipients.findAllActiveAdminIds()).thenReturn(List.of(7L));
    }

    @Test
    void scheduledReportConnectsSeoulSourceWindowToTheSavedReportAndReadyAlert() {
        // UTC 11월 4일 22시는 서울 11월 5일 07시다. 두 정기 작업 모두 완료된 11월 4일을 고른다.
        clock.now = Instant.parse("2026-11-04T22:00:00Z");
        LocalDate reportDate = LocalDate.of(2026, 11, 4);
        Instant from = Instant.parse("2026-11-03T15:00:00Z");
        Instant to = Instant.parse("2026-11-04T15:00:00Z");
        stubDailySources(from, to);

        var aggregateRequest = new JobRequest(SalesDailyAggregateJobProcessor.TYPE, "{}", "test:scheduled-sales-source", null, 0, null);
        Job aggregate = claim(registration.register(aggregateRequest).job(), "aggregate");
        var aggregated = aggregateWorker.execute(execution(aggregate));
        assertThat(results.succeed(aggregate.id(), aggregate.workerId(), aggregate.attempt(), aggregated.resultJson())).isTrue();
        var aggregateResult = mapper.readTree(aggregated.resultJson());
        assertThat(aggregateResult.path("fromDate").asString()).isEqualTo(reportDate.toString());
        assertThat(aggregateResult.path("toDate").asString()).isEqualTo(reportDate.toString());
        int previousAlerts = readyAlertCount();
        Job scheduled = claim(registerScheduled(clock.instant(), reportDate), "report");
        var outcome = worker.execute(execution(scheduled));
        long reportId = reportId(outcome.resultJson());
        var saved = store.get(reportId);
        assertThat(saved.jobId()).isEqualTo(scheduled.id());
        assertThat(saved.source()).isEqualTo(SalesReport.Source.SCHEDULED);
        assertThat(saved.periodType()).isEqualTo(DAILY);
        assertThat(saved.startDate()).isEqualTo(reportDate);
        assertThat(saved.endDate()).isEqualTo(reportDate);
        assertThat(saved.result().path("zone").asString()).isEqualTo("Asia/Seoul");
        assertThat(saved.result().path("missingDates")).isEqualTo(mapper.readTree("[]"));
        assertThat(saved.result().path("currencies")).satisfiesExactly(
            krw -> {
                assertThat(krw.path("currency").asString()).isEqualTo("KRW");
                assertThat(krw.path("totals").path("orderCount").asLong()).isEqualTo(2);
                assertThat(krw.path("totals").path("grossAmount").asLong()).isEqualTo(100_000);
                assertThat(krw.path("totals").path("refundedAmount").asLong()).isEqualTo(20_000);
                assertThat(krw.path("totals").path("netAmount").asLong()).isEqualTo(80_000);
                assertThat(krw.path("paymentMethods")).isEqualTo(mapper.readTree("""
                    [{"method":"CARD","approvalCount":2,"grossApprovedAmount":90000},
                     {"method":"EASY_PAY","approvalCount":1,"grossApprovedAmount":30000}]
                    """));
            },
            usd -> {
                assertThat(usd.path("currency").asString()).isEqualTo("USD");
                assertThat(usd.path("totals").path("orderCount").asLong()).isOne();
                assertThat(usd.path("totals").path("grossAmount").asLong()).isEqualTo(4_500);
                assertThat(usd.path("totals").path("refundedAmount").asLong()).isEqualTo(500);
                assertThat(usd.path("totals").path("netAmount").asLong()).isEqualTo(4_000);
                assertThat(usd.path("paymentMethods")).isEqualTo(mapper.readTree("""
                    [{"method":"CARD","approvalCount":1,"grossApprovedAmount":4500}]
                    """));
            }
        );
        assertThat(readyAlertCount()).isEqualTo(previousAlerts);
        var original = store.findForJobResult(scheduled.id(), outcome.resultJson()).orElseThrow();
        var detail = reports.getReport(reportId);
        var list = reports.getReports(SalesReportPeriodUnit.DAILY, 0, 20);
        assertThat(detail.aiSummary()).isNull();

        assertThat(results.succeed(scheduled.id(), scheduled.workerId(), scheduled.attempt(), outcome.resultJson())).isTrue();

        assertThat(jdbc.queryForObject("""
            select count(*) from operations.job where type = ? and dedup_key = ?
            """, Long.class, SalesReportSummaryProcessor.TYPE, SalesReportSummaryProcessor.dedupKey(scheduled.id()))).isZero();
        assertThat(store.findForJobResult(scheduled.id(), outcome.resultJson())).contains(original);
        assertThat(reports.getReport(reportId)).isEqualTo(detail);
        assertThat(reports.getReports(SalesReportPeriodUnit.DAILY, 0, 20)).isEqualTo(list);
        assertThat(jobAdmin.getJob(scheduled.id(), 7L, Set.of(AdminPermission.REPORT_READ)).salesReportId())
            .isEqualTo(Long.toString(reportId));

        verify(orders).summarize(from.toString(), to.toString());
        verify(payments).summarize(from.toString(), to.toString());
        verifyNoMoreInteractions(orders, payments);
        assertThat(jobs.findSucceededResultJson(scheduled.id(), TYPE).map(this::reportId)).contains(reportId);
        assertThat(readyAlertCount()).isEqualTo(previousAlerts + 1);
        assertThat(jdbc.query("""
            select recipient_member_id, title from operations.notification
            where kind = 'REPORT_READY' and link_path = ?
            """, (row, index) -> tuple(row.getLong("recipient_member_id"), row.getString("title")),
            "/admin/reports/sales/" + reportId))
            .containsExactly(tuple(7L, "일간 매출 리포트가 준비되었습니다 (2026-11-04)"));
        verify(readyPush).enqueue(argThat(batch -> batch.size() == 1 && batch.getFirst().kind() == REPORT_READY
            && batch.getFirst().linkPath().equals("/admin/reports/sales/" + reportId)));
    }

    @Test
    void keepsCommittedScheduledReportWhenReadyRecipientsFail() {
        Instant reference = Instant.parse("2026-11-17T16:00:00Z");
        clock.now = reference;
        LocalDate date = LocalDate.of(2026, 11, 17);
        dailyWriter.replace(summaryDay(date, 1_000));
        int previousAlerts = readyAlertCount();

        Job scheduled = claim(registerScheduled(reference, date), "recipient-failure");
        var outcome = worker.execute(execution(scheduled));
        long reportId = reportId(outcome.resultJson());
        var original = store.get(reportId);
        assertThat(original.jobId()).isEqualTo(scheduled.id());
        assertThat(original.source()).isEqualTo(SalesReport.Source.SCHEDULED);

        var observedResult = new AtomicReference<String>();
        when(recipients.findAllActiveAdminIds()).thenAnswer(ignored -> {
            observedResult.set(jobs.findSucceededResultJson(scheduled.id(), TYPE).orElse(null));
            throw new IllegalStateException("synthetic recipient lookup failure");
        });

        transactions.executeWithoutResult(status -> {
            assertThat(results.succeed(scheduled.id(), scheduled.workerId(), scheduled.attempt(), outcome.resultJson())).isTrue();
            verifyNoInteractions(recipients, readyPush);
            assertThat(alertCount(reportId)).isZero();
        });

        assertThat(observedResult.get()).isEqualTo(outcome.resultJson());
        assertThat(trigger.trigger(reference, DAILY)).isEqualTo(ALREADY_REGISTERED);
        verify(recipients).findAllActiveAdminIds();
        verifyNoInteractions(readyPush);
        assertThat(jobs.findById(scheduled.id())).get().satisfies(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(reportId(job.resultJson())).isEqualTo(reportId);
        });
        assertThat(jobs.findActiveByDedupKey(TYPE, scheduled.dedupKey())).isEmpty();
        assertThat(store.get(reportId)).isEqualTo(original);
        assertThat(reportCount(scheduled.id())).isOne();
        assertThat(readyAlertCount()).isEqualTo(previousAlerts);
    }

    @Test
    void keepsBothIssuedWeeksWhenTheDateLessPlannerSlotRetriesAcrossAStoreWeekBoundary() {
        Instant slot = Instant.parse("2026-11-29T22:30:00Z"); // 서울 11월 30일 월요일 07:30
        clock.now = slot;
        LocalDate firstStart = LocalDate.of(2026, 11, 23);
        LocalDate retryStart = firstStart.plusWeeks(1);
        var unit = SalesReportPeriodUnit.WEEKLY;
        var permissions = Set.of(AdminPermission.REPORT_READ);
        String payload = "{\"period\":\"WEEKLY\"}";
        String slotKey = "planner:WEEKLY:Asia/Seoul:2026-11-30T07:30:00";
        var schedule = new JobProperties.Planner.Schedule(
            TYPE, JobProperties.Planner.Cadence.WEEKLY, LocalTime.of(7, 30), ZoneId.of("Asia/Seoul"), DayOfWeek.MONDAY, null, payload, 0);
        var defaults = jobProperties.planner();
        var configured = new JobProperties.Planner(true, defaults.initialDelay(), defaults.fixedDelay(), defaults.lockAtMost(), defaults.catchUp(),
            List.of(schedule));
        var properties = new JobProperties(jobProperties.worker(), jobProperties.leaseSweep(), jobProperties.retry(), jobProperties.result(), configured);
        var planner = new JobSchedulePlannerProcessor(properties, jobs, registration, handlers, plannerLock);

        dailyWriter.replace(summaryDay(firstStart, 100));
        assertThat(planner.plan(slot)).isOne();
        var scheduled = jobs.findActiveByDedupKey(TYPE, slotKey).orElseThrow();
        assertThat(scheduled.payloadJson()).isEqualTo(payload);
        assertThat(scheduled.scheduledAt()).isEqualTo(slot);
        assertThat(planner.plan(slot.plusSeconds(1))).isZero();
        assertThat(observation.observe(unit, firstStart).status().code()).isEqualTo("NOT_RUN");

        var first = claim(scheduled, "legacy-weekly-first");
        var firstOutcome = worker.execute(execution(first));
        long firstId = reportId(firstOutcome.resultJson());
        var firstReport = reports.getReport(firstId);
        assertThat(firstReport.source().code()).isEqualTo("SCHEDULED");
        assertThat(firstReport.startDate()).isEqualTo(firstStart);
        assertThat(firstReport.endDate()).isEqualTo(firstStart.plusDays(6));
        assertThat(firstReport.result().at("/currencies/0/totals/netAmount").asLong()).isEqualTo(100);
        var firstObservation = observation.observe(unit, firstStart);
        assertThat(firstObservation.status().code()).isEqualTo("GENERATED");
        assertThat(firstObservation.reportId()).isEqualTo(firstReport.reportId());
        assertThat(firstObservation.jobId()).isEqualTo(Long.toString(first.id()));

        assertThat(results.fail(first.id(), first.workerId(), first.attempt(), "SYNTHETIC_PUBLICATION_INTERRUPTED", null, true)).isTrue();
        var waiting = jobs.findById(first.id()).orElseThrow();
        assertThat(waiting.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(waiting.scheduledAt()).isAfter(slot);
        assertThat(jobAdmin.getJob(first.id(), 7L, permissions).salesReportId()).isNull();
        assertThat(reports.getReport(firstId)).isEqualTo(firstReport);
        assertThat(observation.observe(unit, firstStart)).isEqualTo(firstObservation);
        assertThat(reports.getReports(unit, 0, 100).contents()).filteredOn(item -> firstObservation.jobId().equals(item.jobId()))
            .extracting(SalesReportAdminItem::reportId).containsExactly(firstReport.reportId());
        assertThat(alertCount(firstId)).isZero();

        // date 없는 플래너 작업은 재시도에도 이번 실행 시점의 완료 기간을 사용한다.
        clock.now = Instant.parse("2026-12-06T15:00:01Z"); // 서울 12월 7일, 아직 다음 슬롯 시각 전
        dailyWriter.replace(summaryDay(retryStart, 220));
        assertThat(observation.observe(unit, retryStart).status().code()).isEqualTo("NOT_RUN");
        var resumed = claim(waiting, "legacy-weekly-retry");
        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(resumed.dedupKey()).isEqualTo(slotKey);
        assertThat(resumed.payloadJson()).isEqualTo(payload);
        var recovered = worker.execute(execution(resumed));
        long retryId = reportId(recovered.resultJson());
        var retryReport = reports.getReport(retryId);
        assertThat(retryReport.startDate()).isEqualTo(retryStart);
        assertThat(retryReport.endDate()).isEqualTo(retryStart.plusDays(6));
        assertThat(retryReport.result().at("/currencies/0/totals/netAmount").asLong()).isEqualTo(220);
        var retryObservation = observation.observe(unit, null);
        assertThat(retryObservation.status().code()).isEqualTo("GENERATED");
        assertThat(retryObservation.reportId()).isEqualTo(retryReport.reportId());
        assertThat(retryObservation.jobId()).isEqualTo(firstObservation.jobId());
        assertThat(jobAdmin.getJob(first.id(), 7L, permissions).salesReportId()).isNull();
        assertThat(alertCount(retryId)).isZero();

        assertThat(results.succeed(resumed.id(), resumed.workerId(), resumed.attempt(), recovered.resultJson())).isTrue();
        assertThat(jobAdmin.getJob(first.id(), 7L, permissions).salesReportId()).isEqualTo(retryReport.reportId());
        assertThat(observation.observe(unit, firstStart)).isEqualTo(firstObservation);
        assertThat(observation.observe(unit, null)).isEqualTo(retryObservation);
        assertThat(reports.getReport(firstId)).isEqualTo(firstReport);
        assertThat(reports.getReports(unit, 0, 100).contents())
            .filteredOn(item -> firstObservation.jobId().equals(item.jobId()))
            .extracting(SalesReportAdminItem::reportId).containsExactly(retryReport.reportId(), firstReport.reportId());
        assertThat(reportCount(first.id())).isEqualTo(2);
        assertThat(alertCount(firstId)).isZero();
        assertThat(alertCount(retryId)).isOne();
        assertThat(planner.plan(clock.instant())).isZero();
        verifyNoMoreInteractions(orders, payments, categories);
    }

    @Test
    void keepsCurrentAndPreviousSalesFromOneSnapshotAcrossACommittedRecompute() {
        clock.now = Instant.parse("2026-12-13T15:00:01Z"); // 서울 12월 14일 월요일, UTC는 아직 일요일이다.
        LocalDate start = LocalDate.of(2026, 12, 7);
        LocalDate previousStart = start.minusWeeks(1);
        var period = SalesReportPeriod.containing(WEEKLY, start);
        dailyWriter.replace(new SalesDailyReport(start, "v1", true, clock.instant(), List.of(summary(100, 100)),
            List.of(product(100)), List.of(new SalesDailyReport.PaymentMethod("KRW", "CARD", 1, 120))));
        dailyWriter.replace(summaryDay(previousStart, 50));
        dailyWriter.replace(summaryDay(period.endDate().plusDays(1), 990));

        assertThat(trigger.trigger(clock.instant(), WEEKLY)).isEqualTo(REGISTERED);
        Job running = claim(jobs.findActiveByDedupKey(TYPE, "sales-report:scheduled:WEEKLY:" + start).orElseThrow(), "weekly-snapshot");
        var write = new TransactionTemplate(transactionManager);
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var recomputed = new AtomicBoolean();
        sqlObserver.afterNextProductSum(() -> {
            write.executeWithoutResult(status -> {
                dailyWriter.replace(new SalesDailyReport(start, "v1", false, clock.instant(), List.of(summary(300, 0)),
                    List.of(product(250)), List.of(new SalesDailyReport.PaymentMethod("KRW", "EASY_PAY", 1, 350))));
                dailyWriter.replace(summaryDay(start.plusDays(1), 40));
                dailyWriter.replace(summaryDay(previousStart, 75));
            });
            recomputed.set(true);
        });

        JobOutcome original;
        try {
            original = worker.execute(execution(running));
        } finally {
            sqlObserver.clear();
        }
        assertThat(recomputed).isTrue();
        long firstReportId = reportId(original.resultJson());
        var originalSnapshot = store.findForJobResult(running.id(), original.resultJson()).orElseThrow();
        var first = store.get(firstReportId);
        assertThat(first.definitionVersion()).isEqualTo(SalesReport.DEFINITION_VERSION);
        assertThat(first.periodType()).isEqualTo(WEEKLY);
        assertThat(first.startDate()).isEqualTo(start);
        assertThat(first.endDate()).isEqualTo(period.endDate());
        assertThat(first.result().path("zone").asString()).isEqualTo("Asia/Seoul");
        assertThat(first.result().path("missingDates")).isEqualTo(mapper.valueToTree(period.dates().stream().skip(1).map(LocalDate::toString).toList()));
        assertThat(first.result().path("truncatedDates")).isEqualTo(mapper.readTree("[\"2026-12-07\"]"));
        var before = first.result().path("currencies").get(0);
        assertThat(before.path("currency").asString()).isEqualTo("KRW");
        assertThat(before.path("dailyNetSales")).isEqualTo(mapper.readTree("[{\"date\":\"2026-12-07\",\"netAmount\":0}]"));
        assertThat(before.path("totals").path("netAmount").asLong()).isZero();
        assertThat(before.path("topProducts").get(0).path("lineAmount").asLong()).isEqualTo(100);
        assertThat(before.path("paymentMethods")).isEqualTo(mapper.readTree("[{\"method\":\"CARD\",\"approvalCount\":1,\"grossApprovedAmount\":120}]"));
        assertThat(before.path("comparison").path("previousNetAmount").asLong()).isEqualTo(50);

        var requestedJob = registration.register(new JobRequest(TYPE, """
            {"period":"WEEKLY","date":"2026-12-07","source":"REQUESTED"}
            """, "test:weekly-snapshot-independent", 7L, 0, null)).job();
        var fresh = worker.execute(execution(claim(requestedJob, "weekly-recomputed")));
        long freshReportId = reportId(fresh.resultJson());
        assertThat(freshReportId).isNotEqualTo(firstReportId);
        var latest = store.get(freshReportId);
        assertThat(latest.result().path("missingDates")).isEqualTo(mapper.valueToTree(period.dates().stream().skip(2).map(LocalDate::toString).toList()));
        assertThat(latest.result().path("truncatedDates")).isEqualTo(mapper.readTree("[]"));
        var after = latest.result().path("currencies").get(0);
        assertThat(after.path("dailyNetSales")).isEqualTo(mapper.readTree("""
            [{"date":"2026-12-07","netAmount":300},{"date":"2026-12-08","netAmount":40}]
            """));
        assertThat(after.path("totals").path("netAmount").asLong()).isEqualTo(340);
        assertThat(after.path("topProducts").get(0).path("lineAmount").asLong()).isEqualTo(250);
        assertThat(after.path("paymentMethods")).isEqualTo(mapper.readTree("[{\"method\":\"EASY_PAY\",\"approvalCount\":1,\"grossApprovedAmount\":350}]"));
        assertThat(after.path("comparison").path("previousNetAmount").asLong()).isEqualTo(75);
        assertThat(store.get(firstReportId)).isEqualTo(first);

        var unit = SalesReportPeriodUnit.WEEKLY;
        var permissions = Set.of(AdminPermission.REPORT_READ);
        var scheduledDetail = reports.getReport(firstReportId);
        var requestedDetail = reports.getReport(freshReportId);
        var publicationHistory = reports.getReports(unit, 0, 100).contents().stream()
            .filter(item -> item.startDate().equals(start)).toList();
        assertThat(publicationHistory).extracting(SalesReportAdminItem::reportId, item -> item.source().code())
            .containsExactly(tuple(requestedDetail.reportId(), "REQUESTED"), tuple(scheduledDetail.reportId(), "SCHEDULED"));
        var slotObservation = observation.observe(unit, start);
        assertThat(slotObservation.status().code()).isEqualTo("GENERATED");
        assertThat(slotObservation.reportId()).isEqualTo(scheduledDetail.reportId());
        assertThat(slotObservation.jobId()).isEqualTo(Long.toString(running.id()));
        assertThat(jobAdmin.getJob(running.id(), 7L, permissions).salesReportId()).isNull();

        transactions.executeWithoutResult(status -> {
            assertThat(results.succeed(running.id(), running.workerId(), running.attempt(), original.resultJson())).isTrue();
            status.setRollbackOnly();
        });
        assertThat(jobs.findSucceededResultJson(running.id(), TYPE)).isEmpty();
        assertThat(jobAdmin.getJob(running.id(), 7L, permissions).salesReportId()).isNull();
        assertThat(observation.observe(unit, start)).isEqualTo(slotObservation);
        assertThat(reports.getReports(unit, 0, 100).contents()).filteredOn(item -> item.startDate().equals(start))
            .containsExactlyElementsOf(publicationHistory);
        clock.now = clock.instant().plus(LEASE).plusSeconds(1);
        assertThat(leases.expire(running.id())).isTrue();
        Job resumed = claim(jobs.findById(running.id()).orElseThrow(), "weekly-snapshot-retry");
        assertThat(resumed.attempt()).isEqualTo(2);
        var recovered = worker.execute(execution(resumed));
        assertThat(recovered).isEqualTo(original);
        assertThat(results.succeed(resumed.id(), resumed.workerId(), resumed.attempt(), recovered.resultJson())).isTrue();

        var committedResult = jobs.findSucceededResultJson(resumed.id(), TYPE);
        assertThat(committedResult).contains(original.resultJson());
        assertThat(committedResult.flatMap(json -> store.findForJobResult(resumed.id(), json))).contains(originalSnapshot);
        assertThat(jobAdmin.getJob(resumed.id(), 7L, permissions).salesReportId()).isEqualTo(scheduledDetail.reportId());
        assertThat(observation.observe(unit, start)).isEqualTo(slotObservation);
        assertThat(reports.getReports(unit, 0, 100).contents()).filteredOn(item -> item.startDate().equals(start))
            .containsExactlyElementsOf(publicationHistory);
        assertThat(reports.getReport(firstReportId)).isEqualTo(scheduledDetail);
        assertThat(reports.getReport(freshReportId)).isEqualTo(requestedDetail);
        assertThat(reportCount(running.id())).isOne();
    }

    private SalesDailyReport summaryDay(LocalDate date, long amount) {
        return new SalesDailyReport(date, "v1", false, clock.instant(), List.of(summary(amount, 0)), List.of(), List.of());
    }

    private static SalesDailyReport.Summary summary(long gross, long refund) {
        return new SalesDailyReport.Summary("KRW", "DOMESTIC", 1, gross, 0, gross, refund, gross - refund, 0, 0);
    }

    private static SalesDailyReport.Product product(long amount) {
        return new SalesDailyReport.Product(404L, "KRW", "합성 상품", 1, amount, 1, null, null, null, null);
    }

    @Test
    void observesSameDateSourceFailureEmptyRecoveryAndOneSavedScheduledReport() {
        clock.now = Instant.parse("2026-11-10T16:00:00Z");
        LocalDate date = LocalDate.of(2026, 11, 10);
        Instant from = Instant.parse("2026-11-09T15:00:00Z");
        Instant to = Instant.parse("2026-11-10T15:00:00Z");
        assertThat(observe(date).status().code()).isEqualTo("NOT_RUN");

        var sourceUnavailable = CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("synthetic-source"));
        doThrow(sourceUnavailable)
            .doReturn(Response.success(new OrderSalesSummaryInternalResponse(from, to, "v1", List.of(), List.of(), false)))
            .when(orders).summarize(from.toString(), to.toString());
        when(payments.summarize(from.toString(), to.toString()))
            .thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(from, to, List.of())));

        var request = new JobRequest(AGGREGATE, "{\"date\":\"2026-11-10\"}", "test:observation:same-date", null, 0, null);
        Job aggregate = claim(registration.register(request).job(), "aggregate-first");
        JobExecutionException failure = catchThrowableOfType(() -> aggregateWorker.execute(execution(aggregate)), JobExecutionException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(SOURCE_UNAVAILABLE);
        assertThat(failure.getMessage()).isEqualTo("salesDate=2026-11-10");
        assertThat(failure.isRetryable()).isTrue();
        assertThat(results.fail(aggregate.id(), aggregate.workerId(), aggregate.attempt(), failure.getErrorCode(), failure.getMessage(), failure.isRetryable()))
            .isTrue();

        Job scheduled = registerScheduled(clock.instant(), date);
        var failed = observe(date);
        assertThat(failed.status().code()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(failed.jobId()).isEqualTo(Long.toString(aggregate.id()));
        assertThat(failed.sourceFailureDate()).isEqualTo(date);
        assertThat(failed.reportId()).isNull();
        assertThat(observe(date.minusDays(1)).status().code()).isEqualTo("NOT_RUN");

        Job retry = jobs.findById(aggregate.id()).orElseThrow();
        assertThat(retry.status()).isEqualTo(JobStatus.QUEUED);
        clock.now = retry.scheduledAt();
        Job recovered = claim(retry, "aggregate-recovery");
        var aggregated = aggregateWorker.execute(execution(recovered));
        assertThat(results.succeed(recovered.id(), recovered.workerId(), recovered.attempt(), aggregated.resultJson())).isTrue();
        assertThat(jobs.findById(recovered.id()).orElseThrow().errorCode()).isNull();
        var aggregateResult = mapper.readTree(aggregated.resultJson());
        assertThat(aggregateResult.path("fromDate").asString()).isEqualTo(date.toString());
        assertThat(aggregateResult.path("toDate").asString()).isEqualTo(date.toString());
        assertThat(observe(date).status().code()).isEqualTo("IN_PROGRESS");
        assertThat(observe(date).sourceFailureDate()).isNull();

        Job running = claim(scheduled, "observation-report");
        assertThat(observe(date).status().code()).isEqualTo("IN_PROGRESS");
        var report = worker.execute(execution(running));
        long reportId = reportId(report.resultJson());
        assertThat(store.get(reportId).result().path("missingDates")).isEqualTo(mapper.readTree("[\"2026-11-10\"]"));
        var generated = observe(date);
        assertThat(generated.status().code()).isEqualTo("GENERATED");
        assertThat(generated.startDate()).isEqualTo(date);
        assertThat(generated.endDate()).isEqualTo(date);
        assertThat(generated.reportId()).isEqualTo(Long.toString(reportId));
        assertThat(generated.jobId()).isEqualTo(Long.toString(running.id()));
        assertThat(jobs.findById(running.id()).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);
        assertThat(worker.execute(execution(running))).isEqualTo(report);
        assertThat(results.succeed(running.id(), running.workerId(), running.attempt(), report.resultJson())).isTrue();
        assertThat(trigger.trigger(clock.instant(), DAILY)).isEqualTo(ALREADY_REGISTERED);
        assertThat(reportCount(running.id())).isOne();
        verify(orders, times(2)).summarize(from.toString(), to.toString());
        verify(payments).summarize(from.toString(), to.toString());
        verifyNoMoreInteractions(orders, payments, categories);
    }

    @Test
    void keepsIssuedReportLinksWhenALateCorrectionFailsAndTheSamePeriodIsRegenerated() {
        clock.now = Instant.parse("2026-11-20T16:00:00Z");
        LocalDate date = LocalDate.of(2026, 11, 20);
        Instant from = Instant.parse("2026-11-19T15:00:00Z");
        Instant to = Instant.parse("2026-11-20T15:00:00Z");
        long memberId = 7L;
        var permissions = Set.of(AdminPermission.REPORT_READ);
        String requestKey = "late-source-correction";
        var periodUnit = SalesReportPeriodUnit.DAILY;
        var period = SalesReportPeriod.containing(DAILY, date);
        var approvals = Response.success(new PaymentApprovalSummaryInternalResponse(from, to, List.of(approval("CARD", "카드", "KRW", 1, 1_000))));
        var unavailable = CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("synthetic-approvals"));
        when(orders.summarize(from.toString(), to.toString())).thenReturn(ordersWithRefund(from, to, 0), ordersWithRefund(from, to, 150),
            ordersWithRefund(from, to, 150));
        when(payments.summarize(from.toString(), to.toString())).thenReturn(approvals).thenThrow(unavailable).thenReturn(approvals);

        Job initialAggregate = claim(registerAggregateFor(date, "test:late-correction:initial"), "initial-aggregate");
        var initial = aggregateWorker.execute(execution(initialAggregate));
        assertThat(results.succeed(initialAggregate.id(), initialAggregate.workerId(), initialAggregate.attempt(), initial.resultJson())).isTrue();
        var initialRows = store.readGenerationRows(period);
        var initialRequest = reports.register(memberId, requestKey, periodUnit, date);
        Job initialReportJob = claim(jobs.findById(Long.parseLong(initialRequest.jobId())).orElseThrow(), "initial-report");
        var initialReport = worker.execute(execution(initialReportJob));
        long initialId = reportId(initialReport.resultJson());
        assertThat(results.succeed(initialReportJob.id(), initialReportJob.workerId(), initialReportJob.attempt(), initialReport.resultJson())).isTrue();
        var issued = reports.getReport(initialId);
        var firstCurrency = issued.result().at("/currencies/0");
        assertThat(firstCurrency.at("/totals/refundedAmount")).isEqualTo(mapper.readTree("0"));
        assertThat(firstCurrency.at("/totals/netAmount").asLong()).isEqualTo(1_000L);
        assertThat(firstCurrency.path("paymentMethods"))
            .isEqualTo(mapper.readTree("[{\"method\":\"CARD\",\"approvalCount\":1,\"grossApprovedAmount\":1000}]"));

        Job correction = claim(registerAggregateFor(date, "test:late-correction:replay"), "correction");
        var failure = catchThrowableOfType(() -> aggregateWorker.execute(execution(correction)), JobExecutionException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(SOURCE_UNAVAILABLE);
        assertThat(failure.getMessage()).isEqualTo("salesDate=" + date);
        assertThat(failure.isRetryable()).isTrue();
        assertThat(results.fail(correction.id(), correction.workerId(), correction.attempt(), failure.getErrorCode(), failure.getMessage(),
            failure.isRetryable())).isTrue();
        assertThat(store.readGenerationRows(period)).isEqualTo(initialRows);
        assertThat(reports.getReport(initialId)).isEqualTo(issued);
        assertThat(jobAdmin.getJob(initialReportJob.id(), memberId, permissions).salesReportId()).isEqualTo(issued.reportId());
        assertThat(reports.getReports(periodUnit, 0, 100).contents()).filteredOn(row -> row.startDate().equals(date))
            .extracting(SalesReportAdminItem::reportId).containsExactly(issued.reportId());

        Job queued = jobs.findById(correction.id()).orElseThrow();
        assertThat(queued.status()).isEqualTo(JobStatus.QUEUED);
        clock.now = queued.scheduledAt();
        Job retry = claim(queued, "correction-retry");
        assertThat(retry.attempt()).isEqualTo(2);
        var corrected = aggregateWorker.execute(execution(retry));
        assertThat(results.succeed(retry.id(), retry.workerId(), retry.attempt(), corrected.resultJson())).isTrue();

        var nextRequest = reports.register(memberId, requestKey, periodUnit, date);
        assertThat(nextRequest.jobId()).isNotEqualTo(initialRequest.jobId());
        Job nextReportJob = claim(jobs.findById(Long.parseLong(nextRequest.jobId())).orElseThrow(), "corrected-report");
        var nextReport = worker.execute(execution(nextReportJob));
        long nextId = reportId(nextReport.resultJson());
        assertThat(nextId).isNotEqualTo(initialId);
        assertThat(jobAdmin.getJob(nextReportJob.id(), memberId, permissions).salesReportId()).isNull();
        assertThat(results.succeed(nextReportJob.id(), nextReportJob.workerId(), nextReportJob.attempt(), nextReport.resultJson())).isTrue();
        var reissued = reports.getReport(nextId);
        assertThat(reissued.startDate()).isEqualTo(issued.startDate()).isEqualTo(date);
        assertThat(reissued.endDate()).isEqualTo(issued.endDate()).isEqualTo(date);
        assertThat(reissued.result().at("/currencies/0/totals/refundedAmount").asLong()).isEqualTo(150L);
        assertThat(reissued.result().at("/currencies/0/totals/netAmount").asLong()).isEqualTo(850L);
        assertThat(reissued.result().at("/currencies/0/paymentMethods")).isEqualTo(firstCurrency.path("paymentMethods"));
        assertThat(reports.getReport(initialId)).isEqualTo(issued);
        assertThat(jobAdmin.getJob(initialReportJob.id(), memberId, permissions).salesReportId()).isEqualTo(issued.reportId());
        assertThat(jobAdmin.getJob(nextReportJob.id(), memberId, permissions).salesReportId()).isEqualTo(reissued.reportId());
        assertThat(reports.getReports(periodUnit, 0, 100).contents()).filteredOn(row -> row.startDate().equals(date))
            .extracting(SalesReportAdminItem::reportId).containsExactly(reissued.reportId(), issued.reportId());
        verify(orders, times(3)).summarize(from.toString(), to.toString());
        verify(payments, times(3)).summarize(from.toString(), to.toString());
        verifyNoMoreInteractions(orders, payments, categories);
    }

    @Test
    void separatesAggregateTimeoutMissingDaysAndConfirmedZeroInTheAssistantRead() {
        clock.now = Instant.parse("2020-01-13T16:00:00Z");
        var zone = ZoneId.of("Asia/Seoul");
        var period = SalesReportPeriod.containing(WEEKLY, LocalDate.of(2020, 1, 6));
        LocalDate zeroDate = period.startDate();
        LocalDate timedOutDate = zeroDate.plusDays(1);
        LocalDate missingSourceDate = zeroDate.plusDays(2);
        LocalDate untouchedDate = zeroDate.plusDays(3);
        Instant zeroFrom = zeroDate.atStartOfDay(zone).toInstant();
        Instant timeoutFrom = timedOutDate.atStartOfDay(zone).toInstant();
        Instant missingFrom = missingSourceDate.atStartOfDay(zone).toInstant();
        Instant missingTo = untouchedDate.atStartOfDay(zone).toInstant();
        var owner = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-report-owner", clock.instant());

        when(orders.summarize(zeroFrom.toString(), timeoutFrom.toString())).thenReturn(ordersWithRefund(zeroFrom, timeoutFrom, 1_000L));
        when(payments.summarize(zeroFrom.toString(), timeoutFrom.toString()))
            .thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(zeroFrom, timeoutFrom,
                List.of(approval("CARD", "카드", "KRW", 1, 1_000)))));
        when(orders.summarize(timeoutFrom.toString(), missingFrom.toString())).thenReturn(ordersWithRefund(timeoutFrom, missingFrom, 0L));
        var paymentRequest = Request.create(Request.HttpMethod.GET, "http://payment-service.invalid/internal/v1/payments/approval-summary",
            Map.of(), null, StandardCharsets.UTF_8, null);
        when(payments.summarize(timeoutFrom.toString(), missingFrom.toString())).thenThrow(new RetryableException(-1,
            "synthetic-timeout-marker", Request.HttpMethod.GET, new SocketTimeoutException("synthetic-timeout-marker"),
            (Long) null, paymentRequest));
        when(orders.summarize(missingFrom.toString(), missingTo.toString())).thenReturn(ordersWithRefund(missingFrom, missingTo, 0L));
        when(payments.summarize(missingFrom.toString(), missingTo.toString()))
            .thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(missingFrom, missingTo, null)));

        Job zero = claim(registerAggregateFor(zeroDate, "test:assistant-source:zero"), "zero-aggregate");
        var zeroOutcome = aggregateWorker.execute(execution(zero));
        assertThat(results.succeed(zero.id(), zero.workerId(), zero.attempt(), zeroOutcome.resultJson())).isTrue();

        Job timedOut = claim(registerAggregateFor(timedOutDate, "test:assistant-source:timeout"), "timeout-aggregate");
        var failure = catchThrowableOfType(() -> aggregateWorker.execute(execution(timedOut)), JobExecutionException.class);
        assertThat(failure).hasMessage("salesDate=" + timedOutDate).hasNoCause();
        assertThat(failure.getErrorCode()).isEqualTo(SOURCE_UNAVAILABLE);
        assertThat(failure.isRetryable()).isTrue();
        assertThat(results.fail(timedOut.id(), timedOut.workerId(), timedOut.attempt(), failure.getErrorCode(),
            failure.getMessage(), failure.isRetryable())).isTrue();
        assertThat(jobs.findById(timedOut.id())).hasValueSatisfying(retry -> {
            assertThat(retry.status()).isEqualTo(JobStatus.QUEUED);
            assertThat(retry.errorCode()).isEqualTo(SOURCE_UNAVAILABLE);
            assertThat(retry.scheduledAt()).isAfter(clock.instant());
        });

        // 성공 봉투에서 필수 승인 집계가 빠진 경우는 시간 초과와 다른 작업 종료 상태를 남긴다.
        Job missingSource = claim(registerAggregateFor(missingSourceDate, "test:assistant-source:missing"), "missing-aggregate");
        var invalid = catchThrowableOfType(() -> aggregateWorker.execute(execution(missingSource)), JobExecutionException.class);
        assertThat(invalid).hasMessage("salesDate=" + missingSourceDate).hasNoCause();
        assertThat(invalid.getErrorCode()).isEqualTo("SALES_REPORT_SOURCE_INVALID");
        assertThat(invalid.isRetryable()).isFalse();
        assertThat(results.fail(missingSource.id(), missingSource.workerId(), missingSource.attempt(), invalid.getErrorCode(),
            invalid.getMessage(), invalid.isRetryable())).isTrue();
        assertThat(jobs.findById(missingSource.id())).hasValueSatisfying(rejected -> {
            assertThat(rejected.status()).isEqualTo(JobStatus.FAILED);
            assertThat(rejected.attempt()).isOne();
            assertThat(rejected.errorCode()).isEqualTo("SALES_REPORT_SOURCE_INVALID");
            assertThat(rejected.resultJson()).isNull();
        });

        var unavailable = observe(timedOutDate);
        assertThat(unavailable.status().code()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(unavailable.jobId()).isEqualTo(Long.toString(timedOut.id()));
        assertThat(unavailable.sourceFailureDate()).isEqualTo(timedOutDate);
        var untouched = observe(untouchedDate);
        assertThat(untouched.status().code()).isEqualTo("NOT_RUN");
        assertThat(untouched.jobId()).isNull();
        assertThat(untouched.sourceFailureDate()).isNull();

        int previousAlerts = readyAlertCount();
        var accepted = reports.register(owner.memberId(), "assistant-mixed-source", SalesReportPeriodUnit.WEEKLY, zeroDate);
        Job source = claim(jobs.findById(Long.parseLong(accepted.jobId())).orElseThrow(), "assistant-report");
        var outcome = worker.execute(execution(source));
        assertThat(results.succeed(source.id(), source.workerId(), source.attempt(), outcome.resultJson())).isTrue();
        long reportId = reportId(outcome.resultJson());
        var saved = store.get(reportId);
        assertThat(saved.definitionVersion()).isEqualTo("v2");
        assertThat(saved.result().path("missingDates").valueStream().map(node -> node.asString()).toList())
            .containsExactlyElementsOf(period.dates().stream().skip(1).map(LocalDate::toString).toList());

        // 기존 읽기 진입점에 줄 완료 질문을 합성 저장한다. 질문 접수와 워커 활성화는 필요 없다.
        var prepared = assistant.prepare(owner, new Question(WEEKLY, zeroDate, KRW, source.id(), new UUID(0L, 224L)));
        var request = assistant.toJobRequest(owner, prepared);
        var question = Job.register(9007199254740993L, request.type(), request.payloadJson(), request.dedupKey(),
            request.requestedByMemberId(), 0, clock.instant(), 1)
            .claim("assistant-evidence", clock.instant(), LEASE).succeed(null, clock.instant());
        transactions.executeWithoutResult(status -> jobs.insert(question));

        var response = assistant.get(owner, Long.toString(question.id()));
        assertThat(response.status().code()).isEqualTo("SUCCEEDED");
        assertThat(response.source().status().code()).isEqualTo("SUCCEEDED");
        assertThat(response.source().jobId()).isEqualTo(Long.toString(source.id()));
        var evidence = response.source().evidence();
        assertThat(evidence.status().code()).isEqualTo("PARTIAL");
        assertThat(evidence.reportId()).isEqualTo(Long.toString(reportId));
        assertThat(evidence.dailyNetSales())
            .containsExactly(new AssistantSalesQuestionResponse.Day(zeroDate, MoneyItem.of(0, "KRW")));
        assertThat(evidence.periodNetSales()).isNull();
        assertThat(mapper.writeValueAsString(response))
            .doesNotContain("synthetic-timeout-marker", "SALES_REPORT_SOURCE_UNAVAILABLE", "SALES_REPORT_SOURCE_INVALID");
        assertThat(readyAlertCount()).isEqualTo(previousAlerts);

        verify(orders).summarize(zeroFrom.toString(), timeoutFrom.toString());
        verify(orders).summarize(timeoutFrom.toString(), missingFrom.toString());
        verify(orders).summarize(missingFrom.toString(), missingTo.toString());
        verify(payments).summarize(zeroFrom.toString(), timeoutFrom.toString());
        verify(payments).summarize(timeoutFrom.toString(), missingFrom.toString());
        verify(payments).summarize(missingFrom.toString(), missingTo.toString());
        verifyNoMoreInteractions(orders, payments, categories);
    }

    private static Response<OrderSalesSummaryInternalResponse> ordersWithRefund(Instant from, Instant to, long refund) {
        var group = new OrderSalesSummaryInternalResponse.Group("DOMESTIC", 1L, new Money(1_000L, "KRW"), new Money(0L, "KRW"),
            new Money(1_000L, "KRW"), new Money(refund, "KRW"), new Money(1_000L - refund, "KRW"), refund == 0 ? 0L : 1L, 0L);
        return Response.success(new OrderSalesSummaryInternalResponse(from, to, "v1", List.of(group), List.of(), false));
    }

    @Test
    void separatesAssistantEvidenceBySeoulDateAndRequester() {
        // UTC 날짜는 10일이고 매장 날짜는 11일이다. 기본 일간 조회는 매장 기준으로 끝난 10일을 사용한다.
        clock.now = Instant.parse("2025-02-10T15:30:00Z");
        var latestDate = LocalDate.of(2025, 2, 10);
        var earlierDate = latestDate.minusDays(1);
        var earlierFrom = Instant.parse("2025-02-08T15:00:00Z");
        var latestFrom = Instant.parse("2025-02-09T15:00:00Z");
        var latestTo = Instant.parse("2025-02-10T15:00:00Z");
        var first = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-first-requester", clock.instant());
        var second = new MemberPrincipal(99L, MemberRole.MANAGER, "synthetic-second-requester", clock.instant());
        var key = new UUID(0L, 224L);

        stubNetSalesDay(latestFrom, latestTo, 250L);
        stubNetSalesDay(earlierFrom, latestFrom, 600L);
        aggregateDay(latestDate, "assistant-scope:latest");
        aggregateDay(earlierDate, "assistant-scope:earlier");

        long latestSource = Long.parseLong(reports.register(first.memberId(), "assistant-scope", SalesReportPeriodUnit.DAILY, null).jobId());
        long earlierSource = Long.parseLong(reports.register(second.memberId(), "assistant-scope", SalesReportPeriodUnit.DAILY, earlierDate).jobId());
        assertThat(earlierSource).isNotEqualTo(latestSource);
        long latestReport = finishAssistantSource(latestSource);
        long earlierReport = finishAssistantSource(earlierSource);
        assertThat(earlierReport).isNotEqualTo(latestReport);

        Job latest = completedAssistantQuestion(9_007_199_254_740_994L, first, new Question(DAILY, null, KRW, latestSource, key));
        Job earlier = completedAssistantQuestion(9_007_199_254_740_995L, second, new Question(DAILY, earlierDate, KRW, earlierSource, key));
        assertThat(latest.dedupKey()).isNotEqualTo(earlier.dedupKey());

        var latestAnswer = assistant.get(first, Long.toString(latest.id()));
        assertAssistantDay(latestAnswer, latest, latestSource, latestReport, latestDate, 750L);
        assertAssistantDay(assistant.get(second, Long.toString(earlier.id())), earlier, earlierSource, earlierReport, earlierDate, 400L);
        assertForeignQuestionIsHidden(first, earlier);
        assertForeignQuestionIsHidden(second, latest);

        // 첫 요청자 본인의 리포트라도 질문에 저장된 날짜가 다르면 그 리포트의 근거를 내보내지 않는다.
        Job wrongDate = completedAssistantQuestion(9_007_199_254_740_996L, first,
            new Question(DAILY, earlierDate, KRW, latestSource, new UUID(0L, 225L)));
        var mismatched = assistant.get(first, Long.toString(wrongDate.id())).source();
        assertThat(mismatched.jobId()).isEqualTo(Long.toString(latestSource));
        assertThat(mismatched.status().code()).isEqualTo("SUCCEEDED");
        assertThat(mismatched.startDate()).isEqualTo(earlierDate);
        assertThat(mismatched.endDate()).isEqualTo(earlierDate);
        assertThat(mismatched.evidence().status().code()).isEqualTo("UNVERIFIED");
        assertThat(mismatched.evidence().reportId()).isNull();
        assertThat(mismatched.evidence().generatedAt()).isNull();
        assertThat(mismatched.evidence().dailyNetSales()).isEmpty();
        assertThat(mismatched.evidence().periodNetSales()).isNull();

        // 9일 재집계 응답에 10일 집계가 섞이면 저장된 9일 값을 교체할 수 없다.
        when(orders.summarize(earlierFrom.toString(), latestFrom.toString())).thenReturn(ordersWithRefund(latestFrom, latestTo, 250L));
        Job recompute = claim(registerAggregateFor(earlierDate, "assistant-scope:wrong-window"), "assistant-scope-aggregate");
        assertThatThrownBy(() -> aggregateWorker.execute(execution(recompute))).isInstanceOfSatisfying(JobExecutionException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo("SALES_REPORT_SOURCE_INVALID");
            assertThat(failure.isRetryable()).isFalse();
            assertThat(failure).hasMessage("salesDate=" + earlierDate).hasNoCause();
        });
        assertThat(jdbc.queryForObject("select net_amount from operations.sales_daily_summary where sales_date = ? and currency = 'KRW'",
            Long.class, earlierDate)).isEqualTo(400L);
        assertThat(assistant.get(first, Long.toString(latest.id()))).isEqualTo(latestAnswer);

        verify(orders).summarize(latestFrom.toString(), latestTo.toString());
        verify(orders, times(2)).summarize(earlierFrom.toString(), latestFrom.toString());
        verify(payments).summarize(latestFrom.toString(), latestTo.toString());
        verify(payments).summarize(earlierFrom.toString(), latestFrom.toString());
        verifyNoMoreInteractions(orders, payments, categories);
    }

    private void stubNetSalesDay(Instant from, Instant to, long refund) {
        when(orders.summarize(from.toString(), to.toString())).thenReturn(ordersWithRefund(from, to, refund));
        when(payments.summarize(from.toString(), to.toString())).thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(from, to,
            List.of(approval("CARD", "카드", "KRW", 1L, 1_000L)))));
    }

    private void aggregateDay(LocalDate date, String key) {
        Job job = claim(registerAggregateFor(date, key), "assistant-scope-aggregate");
        var outcome = aggregateWorker.execute(execution(job));
        assertThat(results.succeed(job.id(), job.workerId(), job.attempt(), outcome.resultJson())).isTrue();
    }

    private long finishAssistantSource(long sourceId) {
        Job source = claim(jobs.findById(sourceId).orElseThrow(), "assistant-scope-report");
        var outcome = worker.execute(execution(source));
        assertThat(results.succeed(source.id(), source.workerId(), source.attempt(), outcome.resultJson())).isTrue();
        return reportId(outcome.resultJson());
    }

    private Job completedAssistantQuestion(long questionId, MemberPrincipal requester, Question question) {
        var request = assistant.toJobRequest(requester, assistant.prepare(requester, question));
        return transactions.execute(status -> jobs.insert(Job.register(questionId, request.type(), request.payloadJson(), request.dedupKey(),
            request.requestedByMemberId(), 0, clock.instant(), 1).claim("assistant-scope-question", clock.instant(), LEASE).succeed(null, clock.instant())));
    }

    private static void assertAssistantDay(AssistantSalesQuestionResponse answer, Job question, long sourceId, long reportId, LocalDate date, long amount) {
        assertThat(answer.questionId()).isEqualTo(Long.toString(question.id()));
        assertThat(answer.status().code()).isEqualTo("SUCCEEDED");
        var source = answer.source();
        assertThat(source.jobId()).isEqualTo(Long.toString(sourceId));
        assertThat(source.periodType().code()).isEqualTo("DAILY");
        assertThat(source.startDate()).isEqualTo(date);
        assertThat(source.endDate()).isEqualTo(date);
        assertThat(source.zone()).isEqualTo("Asia/Seoul");
        assertThat(source.currency()).isEqualTo("KRW");
        assertThat(source.status().code()).isEqualTo("SUCCEEDED");
        assertThat(source.evidence().status().code()).isEqualTo("AVAILABLE");
        assertThat(source.evidence().reportId()).isEqualTo(Long.toString(reportId));
        assertThat(source.evidence().dailyNetSales()).containsExactly(new AssistantSalesQuestionResponse.Day(date, MoneyItem.of(amount, "KRW")));
        assertThat(source.evidence().periodNetSales()).isEqualTo(MoneyItem.of(amount, "KRW"));
    }

    private void assertForeignQuestionIsHidden(MemberPrincipal requester, Job question) {
        assertThatThrownBy(() -> assistant.get(requester, Long.toString(question.id())))
            .isInstanceOfSatisfying(AssistantSalesQuestionException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(AssistantSalesQuestionErrorCode.NOT_FOUND));
    }

    @Test
    void readsOnlyExactSystemJobsAndScheduledSnapshotsUsingNewestApplicableIds() {
        LocalDate date = LocalDate.of(2026, 10, 15);
        var daily = SalesReportPeriod.containing(DAILY, date);
        String fixedKey = "sales-report:scheduled:DAILY:" + date;
        store.save(new SalesReport(721L, daily, SalesReport.Source.REQUESTED, null, "v1", "{}", clock.instant()), false);
        store.save(new SalesReport(722L, SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, date), SalesReport.Source.SCHEDULED,
            null, "v1", "{}", clock.instant()), false);
        store.save(new SalesReport(723L, new SalesReportPeriod(DAILY, date, date.plusDays(1)), SalesReport.Source.SCHEDULED,
            null, "v1", "{}", clock.instant()), false);
        registerJob(TYPE, "planner:DAILY:Asia/Seoul:2026-10-16T07:00", null);
        // 같은 날짜 고정 키를 가진 타 유형과 운영자 작업도 시스템 매출 리포트의 근거에서 제외한다.
        transactions.executeWithoutResult(status ->
            jobs.insert(Job.register(726L, "CONTRIBUTION_MARGIN_REPORT", "{}", fixedKey, null, 0, clock.instant(), 1)));
        Job manual = registerJob(TYPE, fixedKey, 7L);
        assertThat(observe(date).status().code()).isEqualTo("NOT_RUN");
        finishWithFailure(manual, "SYNTHETIC_TERMINAL", null);

        Job older = registerJob(TYPE, fixedKey, null);
        finishWithFailure(older, "SYNTHETIC_TERMINAL", null);
        var terminal = observe(date);
        assertThat(terminal.status().code()).isEqualTo("FINISHED_WITHOUT_REPORT");
        assertThat(terminal.jobId()).isEqualTo(Long.toString(older.id()));
        Job latest = registerJob(TYPE, fixedKey, null);
        assertThat(observe(date).status().code()).isEqualTo("IN_PROGRESS");
        assertThat(observe(date).jobId()).isEqualTo(Long.toString(latest.id()));

        Job failed = registerJob(AGGREGATE, "test:observation:older-system", null);
        finishWithFailure(failed, SOURCE_UNAVAILABLE, "salesDate=" + date);
        Job requested = registerJob(AGGREGATE, "test:observation:newer-manual", 7L);
        finishWithFailure(requested, SOURCE_UNAVAILABLE, "salesDate=" + date);
        assertThat(observe(date).status().code()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(observe(date).jobId()).isEqualTo(Long.toString(failed.id()));

        LocalDate otherDate = date.plusDays(1);
        Job unrelated = registerAggregateFor(otherDate, "test:observation:other-date-failure");
        assertThat(observe(date).jobId()).isEqualTo(Long.toString(failed.id()));
        finishWithFailure(unrelated, SOURCE_UNAVAILABLE, "salesDate=" + otherDate);
        assertThat(observe(date).jobId()).isEqualTo(Long.toString(failed.id()));
        assertThat(observe(otherDate).jobId()).isEqualTo(Long.toString(unrelated.id()));

        succeedEmptyAggregate(otherDate, "test:observation:other-date-success");
        assertThat(observe(date).status().code()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(observe(date).jobId()).isEqualTo(Long.toString(failed.id()));
        assertThat(observe(otherDate).status().code()).isEqualTo("NOT_RUN");

        succeedEmptyAggregate(date, "test:observation:target-date-success");
        assertThat(observe(date).status().code()).isEqualTo("IN_PROGRESS");
        assertThat(observe(date).jobId()).isEqualTo(Long.toString(latest.id()));
        Job latestFailure = registerJob(AGGREGATE, "test:observation:latest-system", null);
        finishWithFailure(latestFailure, SOURCE_UNAVAILABLE, "salesDate=" + date);
        assertThat(observe(date).status().code()).isEqualTo("SOURCE_UNAVAILABLE");

        store.save(new SalesReport(724L, daily, SalesReport.Source.SCHEDULED, older.id(), "v1", "{}", clock.instant()), false);
        store.save(new SalesReport(725L, daily, SalesReport.Source.SCHEDULED, null, "v1", "{}", clock.instant()), false);
        var saved = observe(date);
        assertThat(saved.status().code()).isEqualTo("GENERATED");
        assertThat(saved.reportId()).isEqualTo("725");
        assertThat(saved.jobId()).isNull();
        assertThat(saved.sourceFailureDate()).isNull();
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
        verifyNoInteractions(recipients, readyPush);
    }

    @ParameterizedTest
    @CsvSource({
        "WEEKLY, 2024-04-08, 2024-04-14, 2024-04-01, 2024-04-07",
        "MONTHLY, 2024-06-01, 2024-06-30, 2024-05-01, 2024-05-31"
    })
    void generatesPeriodReportsWithFiveBoundedReadsAtBothOrderVolumes(
        SalesReportPeriod.Type type, LocalDate start, LocalDate end, LocalDate previousStart, LocalDate previousEnd
    ) {
        LocalDate beforePrevious = previousStart.minusDays(1);
        LocalDate afterCurrent = end.plusDays(1);
        writeReadBudgetDay(beforePrevious, 11, 9, true);
        writeReadBudgetDay(previousStart, 2, 4, true);
        writeReadBudgetDay(previousEnd, 3, 5, true);
        writeReadBudgetDay(afterCurrent, 13, 12, true);

        for (int krwOrdersPerDay : List.of(1, 250)) {
            writeReadBudgetDay(start, krwOrdersPerDay, 2, false);
            writeReadBudgetDay(end, krwOrdersPerDay, 2, false);
            var sourceRows = dailySourceRows(beforePrevious, afterCurrent);
            String payload = """
                {"period":"%s","date":"%s","source":"REQUESTED"}
                """.formatted(type, start);
            String key = "test:read-budget:" + type + ":" + krwOrdersPerDay;
            Job running = claim(registration.register(new JobRequest(TYPE, payload, key, 7L, 0, null)).job(), "read-budget");

            var queries = new ArrayList<QueryInfo>();
            sqlObserver.capture(queries);
            JobOutcome outcome;
            try {
                outcome = worker.execute(execution(running));
            } finally {
                sqlObserver.clear();
            }

            var currentBounds = List.of(start, end);
            assertThat(queries).as("%s reads for %d KRW orders per day", type, krwOrdersPerDay)
                .filteredOn(query -> sql(query).startsWith("select "))
                .extracting(SalesReportRecoveryPostgresTest::dailyReadRange)
                .containsExactlyInAnyOrder(
                    tuple("sales_daily_summary", currentBounds),
                    tuple("sales_daily_summary", List.of(previousStart, previousEnd)),
                    tuple("sales_daily_product", currentBounds),
                    tuple("sales_daily_product", currentBounds),
                    tuple("sales_daily_payment_method", currentBounds)
                );
            assertThat(queries).filteredOn(query -> !sql(query).startsWith("select ")).singleElement()
                .satisfies(query -> assertThat(sql(query)).startsWith("insert into operations.sales_report "));
            assertThat(dailySourceRows(beforePrevious, afterCurrent)).isEqualTo(sourceRows);

            var report = store.get(reportId(outcome.resultJson())).result();
            assertThat(report.path("truncatedDates").size()).isZero();
            assertThat(report.path("currencies")).satisfiesExactly(
                krw -> assertReadBudgetCurrency(krw, "KRW", krwOrdersPerDay * 2L, 5, 10),
                usd -> assertReadBudgetCurrency(usd, "USD", 4, 9, 7)
            );
            assertThat(results.succeed(running.id(), running.workerId(), running.attempt(), outcome.resultJson())).isTrue();
        }
        verifyNoInteractions(orders, payments, categories);
    }

    private void writeReadBudgetDay(LocalDate date, int krwOrders, int usdOrders, boolean truncated) {
        // Each synthetic order buys a distinct product within its currency, so order volume also varies stored product row count.
        var products = Stream.concat(readBudgetProducts("KRW", krwOrders, 10), readBudgetProducts("USD", usdOrders, 7)).toList();
        dailyWriter.replace(new SalesDailyReport(date, "v1", truncated, clock.instant(),
            List.of(
                new SalesDailyReport.Summary("KRW", "DOMESTIC", krwOrders, krwOrders * 10L, 0, krwOrders * 10L, 0, krwOrders * 10L, 0, 0),
                new SalesDailyReport.Summary("USD", "INTERNATIONAL", usdOrders, usdOrders * 7L, 0, usdOrders * 7L, 0, usdOrders * 7L, 0, 0)
            ), products, List.of(
                new SalesDailyReport.PaymentMethod("KRW", "CARD", krwOrders, krwOrders * 10L),
                new SalesDailyReport.PaymentMethod("USD", "CARD", usdOrders, usdOrders * 7L)
            )));
    }

    private static Stream<SalesDailyReport.Product> readBudgetProducts(String currency, int orders, long lineAmount) {
        return IntStream.range(0, orders).mapToObj(order ->
            new SalesDailyReport.Product(10_000L + order, currency, "합성 상품", 1, lineAmount, 1, null, null, null, null));
    }

    private List<String> dailySourceRows(LocalDate from, LocalDate to) {
        return Stream.of("sales_daily_summary", "sales_daily_product", "sales_daily_payment_method")
            .map(table -> jdbc.queryForObject("""
                select jsonb_agg(to_jsonb(source) order by source.id)::text
                from operations.%s source where source.sales_date between ? and ?
                """.formatted(table), String.class, from, to)).toList();
    }

    private static void assertReadBudgetCurrency(JsonNode section, String currency, long orders, long previousOrders, long unitAmount) {
        assertThat(section.path("currency").asString()).isEqualTo(currency);
        assertThat(section.path("totals").path("orderCount").asLong()).isEqualTo(orders);
        assertThat(section.path("totals").path("netAmount").asLong()).isEqualTo(orders * unitAmount);
        assertThat(section.path("comparison").path("previousOrderCount").asLong()).isEqualTo(previousOrders);
        assertThat(section.path("comparison").path("previousNetAmount").asLong()).isEqualTo(previousOrders * unitAmount);
        assertThat(section.path("categories")).singleElement()
            .satisfies(category -> assertThat(category.path("lineAmount").asLong()).isEqualTo(orders * unitAmount));
        assertThat(section.path("paymentMethods")).singleElement().satisfies(method -> {
            assertThat(method.path("method").asString()).isEqualTo("CARD");
            assertThat(method.path("approvalCount").asLong()).isEqualTo(orders);
            assertThat(method.path("grossApprovedAmount").asLong()).isEqualTo(orders * unitAmount);
        });
    }

    private static Tuple dailyReadRange(QueryInfo query) {
        var range = DAILY_SELECT.matcher(sql(query));
        assertThat(range.find()).as("daily date range in %s", query.getQuery()).isTrue();
        var parameterSets = query.getParametersList();
        assertThat(parameterSets).hasSize(1);
        var binds = parameterSets.getFirst();
        assertThat(binds).extracting(bind -> bind.getArgs()[0]).containsExactly(1, 2);
        return tuple(range.group(1), binds.stream().map(bind -> LocalDate.parse(bind.getArgs()[1].toString())).toList());
    }

    private static String sql(QueryInfo query) {
        return query.getQuery().stripLeading().toLowerCase(Locale.ROOT);
    }

    private void stubDailySources(Instant from, Instant to) {
        var domestic = new OrderSalesSummaryInternalResponse.Group("DOMESTIC", 2L, new Money(95_000L, "KRW"), new Money(5_000L, "KRW"),
            new Money(100_000L, "KRW"), new Money(20_000L, "KRW"), new Money(80_000L, "KRW"), 1L, 0L);
        var international = new OrderSalesSummaryInternalResponse.Group("INTERNATIONAL", 1L, new Money(4_000L, "USD"), new Money(500L, "USD"),
            new Money(4_500L, "USD"), new Money(500L, "USD"), new Money(4_000L, "USD"), 0L, 1L);
        var products = List.of(
            new OrderSalesSummaryInternalResponse.Product("22001", "합성 상품", 2L, new Money(95_000L, "KRW"), 2L),
            new OrderSalesSummaryInternalResponse.Product("22001", "합성 상품", 1L, new Money(4_000L, "USD"), 1L)
        );
        when(orders.summarize(from.toString(), to.toString())).thenReturn(Response.success(
            new OrderSalesSummaryInternalResponse(from, to, "v1", List.of(domestic, international), products, false)));
        when(payments.summarize(from.toString(), to.toString())).thenReturn(Response.success(
            new PaymentApprovalSummaryInternalResponse(from, to, List.of(
                approval("CARD", "카드", "KRW", 2L, 90_000L), approval("EASY_PAY", "간편결제", "KRW", 1L, 30_000L),
                approval("CARD", "카드", "USD", 1L, 4_500L)
            ))));
        when(categories.getCategories(List.of(22001L))).thenReturn(Response.success(new ProductCategoryInternalResponse(List.of())));
    }

    private static PaymentApprovalSummaryInternalResponse.Group approval(String method, String displayName, String currency, long count, long gross) {
        return new PaymentApprovalSummaryInternalResponse.Group(new PaymentApprovalSummaryInternalResponse.Method(method, displayName, displayName), count,
            new PaymentApprovalSummaryInternalResponse.Money(gross, currency));
    }

    private Job registerScheduled(Instant reference, LocalDate date) {
        assertThat(trigger.trigger(reference, DAILY)).isEqualTo(REGISTERED);
        return jobs.findActiveByDedupKey(TYPE, "sales-report:scheduled:DAILY:" + date).orElseThrow();
    }

    private Job registerJob(String type, String key, Long memberId) {
        return registration.register(new JobRequest(type, "{}", key, memberId, 0, null)).job();
    }

    private Job registerAggregateFor(LocalDate date, String key) {
        var payload = mapper.createObjectNode().put("date", date.toString());
        return registration.register(new JobRequest(AGGREGATE, mapper.writeValueAsString(payload), key, null, 0, null)).job();
    }

    private void succeedEmptyAggregate(LocalDate date, String key) {
        ZoneId zone = ZoneId.of("Asia/Seoul");
        Instant from = date.atStartOfDay(zone).toInstant();
        Instant to = date.plusDays(1).atStartOfDay(zone).toInstant();
        when(orders.summarize(from.toString(), to.toString()))
            .thenReturn(Response.success(new OrderSalesSummaryInternalResponse(from, to, "v1", List.of(), List.of(), false)));
        when(payments.summarize(from.toString(), to.toString()))
            .thenReturn(Response.success(new PaymentApprovalSummaryInternalResponse(from, to, List.of())));
        Job running = claim(registerAggregateFor(date, key), "observation-replay");
        var outcome = aggregateWorker.execute(execution(running));
        assertThat(results.succeed(running.id(), running.workerId(), running.attempt(), outcome.resultJson())).isTrue();
    }

    private void finishWithFailure(Job job, String code, String message) {
        Job running = claim(job, "observation-fixture");
        assertThat(results.fail(running.id(), running.workerId(), running.attempt(), code, message, false)).isTrue();
    }

    private SalesReportObservationResponse observe(LocalDate date) {
        return observation.observe(SalesReportPeriodUnit.DAILY, date);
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

    private int readyAlertCount() {
        return jdbc.queryForObject("select count(*) from operations.notification where kind = 'REPORT_READY'", Integer.class);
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

    static class SalesReportSqlObserver implements QueryExecutionListener {

        private final ThreadLocal<Runnable> afterSelect = new ThreadLocal<>();
        private final ThreadLocal<List<QueryInfo>> capture = new ThreadLocal<>();

        void afterNextProductSum(Runnable action) {
            afterSelect.set(action);
        }

        void capture(List<QueryInfo> queries) {
            capture.set(queries);
        }

        void clear() {
            afterSelect.remove();
            capture.remove();
        }

        @Override
        public void beforeQuery(ExecutionInfo execution, List<QueryInfo> queries) {
            List<QueryInfo> captured = capture.get();
            if (captured != null) {
                captured.addAll(queries);
            }
        }

        @Override
        public void afterQuery(ExecutionInfo execution, List<QueryInfo> queries) {
            Runnable action = afterSelect.get();
            if (action != null && execution.isSuccess() && queries.stream().anyMatch(SalesReportSqlObserver::isProductSum)) {
                afterSelect.remove();
                action.run();
            }
        }

        private static boolean isProductSum(QueryInfo query) {
            String statement = sql(query);
            return statement.startsWith("select ") && statement.contains("sales_daily_product ") && statement.contains(" group by ");
        }
    }

    @TestConfiguration
    static class Config {

        @Bean
        SalesReportSqlObserver salesReportSqlObserver() {
            return new SalesReportSqlObserver();
        }

        @Bean
        static BeanPostProcessor observeSalesReportSql(ObjectProvider<SalesReportSqlObserver> observers) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof DataSource source && !(bean instanceof ProxyDataSource)) {
                        return ProxyDataSourceBuilder.create(source).listener(observers.getObject()).build();
                    }
                    return bean;
                }
            };
        }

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
