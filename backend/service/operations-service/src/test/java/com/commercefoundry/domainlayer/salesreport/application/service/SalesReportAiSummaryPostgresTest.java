package com.commercefoundry.domainlayer.salesreport.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiRequest;
import com.commercefoundry.ai.prompt.PromptTemplates;
import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.salesreport.adapter.out.ai.SalesReportAiSummaryAdapter;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryCandidate;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryInput;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAiSummaryEventUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportAiSummaryPort;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesDailyAggregateJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
    "commerce.messaging.outbox.relay.enabled=false",
    "operations.sales-report.ai-summary-enabled=true",
    "ai.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
class SalesReportAiSummaryPostgresTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
        .withInitScript("ddl/operations-schema.sql");

    private static final String SUMMARY_TYPE = SalesReportSummaryProcessor.TYPE;
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final Duration SUMMARY_TIMEOUT = Duration.ofSeconds(30);
    private static final SalesReportPeriod WEEK = SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, LocalDate.of(2026, 11, 23));
    private static final List<String> FACT_IDS = List.of("KRW_GROSS_AMOUNT", "KRW_REFUNDED_AMOUNT", "USD_NET_AMOUNT");
    private static final List<String> FACT_LINES = List.of(
        "저장 집계 기준 KRW 결제 금액은 21,000원입니다.",
        "저장 집계 기준 KRW 환불 금액은 1,000원입니다.",
        "저장 집계 기준 USD 순매출은 23.45달러입니다."
    );

    @Autowired
    private JobRepositoryPort jobs;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private SalesReportAiSummaryEventUseCase registration;

    @Autowired
    private JobWorkerUseCase worker;

    @Autowired
    @Qualifier("jobWorkerTaskExecutor")
    private ThreadPoolTaskExecutor workerExecutor;

    @Autowired
    private SalesReportStoreProcessor store;

    @Autowired
    private SalesReportAdminUseCase admin;

    @Autowired
    private SalesReportAiSummaryInputFacade input;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JobRunProcessor results;

    @Autowired
    private Clock clock;

    @Autowired
    private PromptTemplates templates;

    @MockitoBean
    private NotificationRecipientPort recipients;

    @MockitoBean
    private SalesReportAiSummaryPort ai;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Test
    @DisplayName("같은 종류와 멱등 키의 시스템 성공 결과 중 JSON이 있고 ID가 가장 큰 결과를 읽는다")
    void readsHighestIdSuccessfulSystemResultForMatchingTypeAndDedupKey() {
        String key = SalesReportSummaryProcessor.dedupKey(82001L);
        String otherKey = SalesReportSummaryProcessor.dedupKey(82002L);
        String expected = "{\"fixture\":\"selected\"}";
        String excluded = "{\"fixture\":\"excluded\"}";
        transactions.executeWithoutResult(status -> {
            jobs.insert(successfulJob(82102L, SUMMARY_TYPE, key, null, expected));
            jobs.insert(successfulJob(82101L, SUMMARY_TYPE, key, null, "{\"fixture\":\"older-id\"}"));
            jobs.insert(successfulJob(82103L, SalesReportJobProcessor.TYPE, key, null, excluded));
            jobs.insert(successfulJob(82104L, SUMMARY_TYPE, otherKey, null, excluded));
            jobs.insert(successfulJob(82105L, SUMMARY_TYPE, key, 7L, excluded));
            jobs.insert(successfulJob(82106L, SUMMARY_TYPE, key, null, null));
            jobs.insert(Job.register(82107L, SUMMARY_TYPE, "{}", key, null, 0, NOW, 1).cancel(NOW));
            // 상태 조건을 독립적으로 확인하도록 취소 행에도 유효한 JSON을 넣는다.
            jdbcTemplate.update("update operations.job set result_json = ? where id = ?", excluded, 82107L);
        });

        assertThat(jobs.findSucceededSystemResultJson(SUMMARY_TYPE, key)).contains(expected);
        assertThat(jobs.findSucceededSystemResultJson(SUMMARY_TYPE, SalesReportSummaryProcessor.dedupKey(82003L))).isEmpty();
    }

    @Test
    @DisplayName("성공한 부모 행이 잠겨 있으면 자식 등록을 건너뛰고 잠금 해제 뒤 재전달에는 한 건만 등록한다")
    void lockedParentRemainsSuccessfulWithoutChildUntilReplayAfterUnlock() {
        Job parent = successfulJob(82011L, SalesReportJobProcessor.TYPE, null, null, "{\"reportId\":\"94001\"}");
        String key = SalesReportSummaryProcessor.dedupKey(parent.id());
        transactions.executeWithoutResult(status -> jobs.insert(parent));

        try (var executor = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                assertThat(jdbcTemplate.queryForObject(
                    "select id from operations.job where id = ? for update", Long.class, parent.id()
                )).isEqualTo(parent.id());

                CompletableFuture.runAsync(() -> {
                    assertThatThrownBy(() -> registration.registerAfterSuccess(parent.id())).rootCause()
                        .isInstanceOfSatisfying(SQLException.class, sql -> assertThat(sql.getSQLState()).isEqualTo("55P03"));
                    publishFinished(parent);
                }, executor).orTimeout(10, TimeUnit.SECONDS).join();

                assertThat(childCount(key)).isZero();
                assertThat(dispatchCount(key)).isZero();
            });
        }

        assertThat(jobs.findById(parent.id())).get()
            .satisfies(saved -> {
                assertThat(saved.status()).isEqualTo(JobStatus.SUCCEEDED);
                assertThat(saved.resultJson()).isEqualTo(parent.resultJson());
            });

        publishFinished(parent);
        assertThat(childCount(key)).isEqualTo(1);
        assertThat(dispatchCount(key)).isEqualTo(1);

        transactions.executeWithoutResult(status -> {
            Job child = jobs.findActiveByDedupKey(SUMMARY_TYPE, key).orElseThrow();
            Instant claimAt = child.scheduledAt();
            jobs.update(child.claim("summary-test-worker", claimAt, LEASE).succeed(null, claimAt));
        });
        publishFinished(parent);

        assertThat(childCount(key)).isEqualTo(1);
        assertThat(dispatchCount(key)).isEqualTo(1);
        assertThat(jobs.findActiveByDedupKey(SUMMARY_TYPE, key)).isEmpty();
    }

    @Test
    @DisplayName("늦게 완료된 요약은 요청 당시 확정된 주간 리포트의 기간과 통화별 수치를 보존한다")
    void delayedSummaryRemainsBoundToTheConfirmedReport() throws Exception {
        long parentId = 82021L;
        SalesReport original = report(94021L, parentId, WEEK);
        Job child = registerSummary(original);
        var requestedFacts = new CompletableFuture<List<SalesReportSummaryCandidate>>();
        var response = new CompletableFuture<List<String>>();
        when(ai.select(anyList(), eq(child.id()))).thenAnswer(call -> {
            requestedFacts.complete(call.getArgument(0));
            return response.get(SUMMARY_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        });

        // 금액이 같은 다른 기간의 이력도 요약을 받을 수 없는지 검증한다.
        SalesReport another = report(94022L, parentId, WEEK.previous());
        try {
            assertThat(worker.dispatch(child.id(), child.attempt(), SUMMARY_TYPE)).isEqualTo(JobDispatchResult.STARTED);
            assertThat(requestedFacts.get(SUMMARY_TIMEOUT.toSeconds(), TimeUnit.SECONDS))
                .contains(new SalesReportSummaryCandidate(FACT_IDS.get(0), FACT_LINES.get(0)),
                    new SalesReportSummaryCandidate(FACT_IDS.get(1), FACT_LINES.get(1)),
                    new SalesReportSummaryCandidate(FACT_IDS.get(2), FACT_LINES.get(2)));
            store.save(another, false);
            assertThat(jobs.findById(child.id())).get().extracting(Job::status).isEqualTo(JobStatus.RUNNING);
            assertThat(admin.getReport(original.id()).aiSummary()).isNull();
            assertThat(admin.getReport(another.id()).aiSummary()).isNull();
        } finally {
            response.complete(FACT_IDS);
        }

        var saved = mapper.readTree(awaitSummary(child).resultJson());
        assertThat(saved.path("parentJobId").stringValue()).isEqualTo(Long.toString(parentId));
        assertThat(saved.path("reportId").stringValue()).isEqualTo(Long.toString(original.id()));
        assertThat(saved.path("lines")).isEqualTo(mapper.valueToTree(FACT_LINES));

        assertThat(admin.getReport(original.id()).aiSummary().lines()).containsExactlyElementsOf(FACT_LINES);
        assertThat(admin.getReport(another.id()).aiSummary()).isNull();
        assertStoredSnapshot(original);
        assertStoredSnapshot(another);
    }

    @Test
    @DisplayName("유효한 사실과 함께 원천에 없는 금액이 오면 요약 결과 전체를 저장하지 않는다")
    void inventedAmountDoesNotPersistEvenAlongsideValidFacts() {
        SalesReport original = report(94031L, 82031L, WEEK);
        Job child = registerSummary(original);
        when(ai.select(anyList(), eq(child.id()))).thenReturn(List.of(
            "KRW_GROSS_AMOUNT", "KRW_REFUNDED_AMOUNT", "USD_NET_AMOUNT", "저장 집계 기준 USD 순매출은 90,000.00달러입니다."
        ));

        assertThat(worker.dispatch(child.id(), child.attempt(), SUMMARY_TYPE)).isEqualTo(JobDispatchResult.STARTED);

        assertThat(awaitSummary(child).resultJson()).isNull();
        verify(ai).select(anyList(), eq(child.id()));
        assertThat(admin.getReport(original.id()).aiSummary()).isNull();
        assertStoredSnapshot(original);
    }

    @Test
    @DisplayName("공급자 실패로 요약이 비어도 확정한 리포트와 완료 알림 및 운영자 조회를 보존한다")
    void providerFailurePreservesPublishedReportAndReadyAlert() {
        SalesReport original = report(94041L, 82041L, WEEK);
        var now = clock.instant();
        Job parent = Job.register(original.jobId(), SalesReportJobProcessor.TYPE, "{}", null, null, 0, now, 1)
            .claim("summary-parent-worker", now, LEASE);
        String resultJson = "{\"reportId\":\"" + original.id() + "\"}";
        when(recipients.findAllActiveAdminIds()).thenReturn(List.of(7L));
        transactions.executeWithoutResult(status -> {
            jobs.insert(parent);
            store.save(original, true);
        });

        assertThat(results.succeed(parent.id(), parent.workerId(), parent.attempt(), resultJson)).isTrue();

        Job published = jobs.findById(parent.id()).orElseThrow();
        assertThat(published.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(published.resultJson()).isEqualTo(resultJson);
        assertThat(store.findForJobResult(parent.id(), resultJson)).contains(original);
        List<Long> alerts = readyAlertIds(original.id());
        assertThat(alerts).hasSize(1);
        var detail = admin.getReport(original.id());
        assertThat(detail.aiSummary()).isNull();
        assertThat(detail.result()).isEqualTo(mapper.readTree(original.resultJson()));
        var list = admin.getReports(SalesReportPeriodUnit.WEEKLY, 0, 20);
        assertThat(list.contents()).filteredOn(item -> Long.toString(parent.id()).equals(item.jobId()))
            .singleElement().satisfies(item -> assertThat(item.reportId()).isEqualTo(Long.toString(original.id())));

        String key = SalesReportSummaryProcessor.dedupKey(parent.id());
        Job child = jobs.findActiveByDedupKey(SUMMARY_TYPE, key).orElseThrow();
        AiClient provider = mock(AiClient.class);
        when(provider.complete(any(AiRequest.class), eq(SalesReportAiSummaryAdapter.Selection.class), any()))
            .thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "sales-report-summary", 500, "api_error"));
        var adapter = new SalesReportAiSummaryAdapter(provider, templates, mapper);
        when(ai.select(anyList(), eq(child.id()))).thenAnswer(call -> adapter.select(call.getArgument(0), call.getArgument(1)));

        assertThat(worker.dispatch(child.id(), child.attempt(), SUMMARY_TYPE)).isEqualTo(JobDispatchResult.STARTED);

        assertThat(awaitSummary(child).resultJson()).isNull();
        var request = ArgumentCaptor.forClass(AiRequest.class);
        verify(provider).complete(request.capture(), eq(SalesReportAiSummaryAdapter.Selection.class), any());
        assertThat(request.getValue().callerRef()).isEqualTo("job:" + child.id());
        assertThat(childCount(key)).isOne();
        assertThat(jobs.findById(parent.id())).contains(published);
        assertThat(store.findForJobResult(parent.id(), resultJson)).contains(original);
        assertThat(admin.getReport(original.id())).isEqualTo(detail);
        assertThat(admin.getReports(SalesReportPeriodUnit.WEEKLY, 0, 20)).isEqualTo(list);
        assertThat(readyAlertIds(original.id())).containsExactlyElementsOf(alerts);
    }

    @Test
    @DisplayName("집계가 끝난 매출 0인 날이 있는 주간 리포트를 요약하고 확인한 날짜를 결과에 남긴다")
    void summarizesAWeekWithAConfirmedZeroSalesDay() {
        String snapshot = """
            {
              "periodType":"WEEKLY","startDate":"%s","endDate":"%s","missingDates":["2026-11-25"],"previousMissingDateCount":7,"notices":[],
              "currencies":[{"currency":"KRW","totals":{"orderCount":3,"grossAmount":21000,"refundedAmount":1000,"netAmount":20000}}]
            }
            """.formatted(WEEK.startDate(), WEEK.endDate());
        SalesReport confirmed = new SalesReport(94051L, WEEK, SalesReport.Source.SCHEDULED, 82051L, SalesReport.DEFINITION_VERSION, snapshot, NOW);
        Job child = registerSummary(confirmed);
        List<String> selection = List.of("KRW_GROSS_AMOUNT", "KRW_REFUNDED_AMOUNT", "KRW_NET_AMOUNT");
        when(ai.select(anyList(), eq(child.id()))).thenReturn(selection);
        // 리포트 작업과 같은 시각에 끝난 집계는 근거가 아니다.
        insertAggregate(82052L, NOW);
        assertThat(input.findInput(confirmed.jobId())).get().extracting(SalesReportSummaryInput::zeroSales).isEqualTo(SalesReportZeroSales.NONE);

        insertAggregate(82053L, NOW.minusMillis(1));
        assertThat(worker.dispatch(child.id(), child.attempt(), SUMMARY_TYPE)).isEqualTo(JobDispatchResult.STARTED);

        var saved = mapper.readTree(awaitSummary(child).resultJson());
        assertThat(saved.path("version").stringValue()).isEqualTo("v2");
        assertThat(saved.path("zeroSalesDates")).isEqualTo(mapper.valueToTree(List.of("2026-11-25")));
        assertThat(saved.path("previousPeriodConfirmed").booleanValue()).isFalse();
        assertThat(jdbcTemplate.update("delete from operations.job where id in (?, ?)", 82052L, 82053L)).isEqualTo(2);
        assertThat(admin.getReport(confirmed.id()).aiSummary().lines()).containsExactly(FACT_LINES.get(0), FACT_LINES.get(1),
            "저장 집계 기준 KRW 순매출은 20,000원입니다.");
        assertStoredSnapshot(confirmed);
    }

    private void insertAggregate(long id, Instant finishedAt) {
        Instant startedAt = NOW.minusSeconds(60);
        String result = "{\"processedDays\":7,\"truncatedDays\":0,\"fromDate\":\"%s\",\"toDate\":\"%s\"}".formatted(WEEK.startDate(), WEEK.endDate());
        transactions.executeWithoutResult(status -> jobs.insert(Job.register(id, SalesDailyAggregateJobProcessor.TYPE, "{}", null, null, 0, startedAt, 1)
            .claim("aggregate-test-worker", startedAt, LEASE.multipliedBy(2)).succeed(result, finishedAt)));
    }

    private List<Long> readyAlertIds(long reportId) {
        return jdbcTemplate.queryForList("""
            select id from operations.notification
            where kind = 'REPORT_READY' and recipient_member_id = ? and link_path = ?
            """, Long.class, 7L, "/admin/reports/sales/" + reportId);
    }

    private Job registerSummary(SalesReport report) {
        long parentId = report.jobId();
        Job parent = successfulJob(parentId, SalesReportJobProcessor.TYPE, null, null, "{\"reportId\":\"" + report.id() + "\"}");
        transactions.executeWithoutResult(status -> {
            jobs.insert(parent);
            store.save(report, true);
        });
        registration.registerAfterSuccess(parentId);
        return jobs.findActiveByDedupKey(SUMMARY_TYPE, SalesReportSummaryProcessor.dedupKey(parentId)).orElseThrow();
    }

    private Job awaitSummary(Job child) {
        Job finished = await().atMost(SUMMARY_TIMEOUT).until(() -> jobs.findById(child.id()).orElseThrow(),
            saved -> saved.status().isFinished());
        // 결과 커밋 뒤 워커 슬롯이 반환되어야 다음 요약을 실행할 수 있다.
        await().atMost(SUMMARY_TIMEOUT).until(() -> workerExecutor.getActiveCount() == 0);
        assertThat(finished.status()).isEqualTo(JobStatus.SUCCEEDED);
        return finished;
    }

    private void assertStoredSnapshot(SalesReport report) {
        var detail = admin.getReport(report.id());
        assertThat(detail.startDate()).isEqualTo(report.period().startDate());
        assertThat(detail.endDate()).isEqualTo(report.period().endDate());
        assertThat(detail.result()).isEqualTo(mapper.readTree(report.resultJson()));
    }

    private static SalesReport report(long id, long parentId, SalesReportPeriod period) {
        String snapshot = """
            {
              "periodType":"WEEKLY","startDate":"%s","endDate":"%s",
              "missingDates":[],"previousMissingDateCount":7,"notices":[],
              "currencies":[
                {"currency":"KRW","totals":{"orderCount":3,"grossAmount":21000,"refundedAmount":1000,"netAmount":20000}},
                {"currency":"USD","totals":{"orderCount":2,"grossAmount":2500,"refundedAmount":155,"netAmount":2345}}
              ]
            }
            """.formatted(period.startDate(), period.endDate());
        return new SalesReport(id, period, SalesReport.Source.SCHEDULED, parentId, SalesReport.DEFINITION_VERSION, snapshot, NOW);
    }

    private void publishFinished(Job parent) {
        transactions.executeWithoutResult(status -> events.publishEvent(JobFinishedEvent.of(parent)));
    }

    private long childCount(String key) {
        return jdbcTemplate.queryForObject(
            "select count(*) from operations.job where type = ? and dedup_key = ?", Long.class, SUMMARY_TYPE, key
        );
    }

    /** 이 부모의 자식 작업 실행 메시지만 센다 — 같은 클래스의 다른 시험이 남긴 outbox 행과 섞이지 않는다. */
    private long dispatchCount(String key) {
        return jdbcTemplate.queryForObject("""
            select count(*) from operations.outbox
            where aggregate_type = ? and event_type = ?
                and aggregate_id in (select cast(id as varchar(100)) from operations.job where type = ? and dedup_key = ?)
            """, Long.class, JobRunMessage.AGGREGATE_TYPE, JobRunMessage.EVENT_TYPE, SUMMARY_TYPE, key
        );
    }

    private static Job successfulJob(long id, String type, String key, Long memberId, String resultJson) {
        return Job.register(id, type, "{}", key, memberId, 0, NOW, 1)
            .claim("summary-test-worker", NOW, LEASE)
            .succeed(resultJson, NOW);
    }
}
