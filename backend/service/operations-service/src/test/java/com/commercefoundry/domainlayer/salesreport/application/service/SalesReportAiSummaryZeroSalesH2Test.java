package com.commercefoundry.domainlayer.salesreport.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobSystemObservationReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemCompletion;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportContent;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportAiSummaryPort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesDailyAggregateJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportAiSummaryJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** 기록이 없는 날의 근거를 실제 작업 행에서 읽어 요약 저장과 조회까지 잇는다. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:sales-report-ai-zero-sales;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
        + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.jobs.worker.enabled=false",
    "operations.sales-report.ai-summary-enabled=true",
    "operations.sales-report.zone=Asia/Seoul",
    "ai.enabled=false"
})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SalesReportAiSummaryZeroSalesH2Test {

    private static final String AGGREGATE = SalesDailyAggregateJobProcessor.TYPE;
    private static final long PARENT_ID = 85_001;
    private static final long REPORT_ID = 95_001;
    private static final long CHILD_ID = 86_001;
    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 11, 25);
    private static final SalesReportPeriod WEEK = SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, WEDNESDAY);
    /** 서울 2026-11-30 06:00 · 06:05 · 07:30. */
    private static final Instant AGGREGATE_STARTED_AT = Instant.parse("2026-11-29T21:00:00Z");
    private static final Instant AGGREGATE_FINISHED_AT = Instant.parse("2026-11-29T21:05:00Z");
    private static final Instant REPORT_STARTED_AT = Instant.parse("2026-11-29T22:30:00Z");
    private static final String WEEK_RESULT = aggregateResult(WEEK.startDate(), WEEK.endDate(), 7);
    private static final String WEDNESDAY_RESULT = aggregateResult(WEDNESDAY, WEDNESDAY, 1);
    private static final List<String> SELECTED = List.of("KRW_ORDER_COUNT", "KRW_NET_AMOUNT", "KRW_NET_AMOUNT_CHANGE");
    private static final List<String> LINES = List.of("저장 집계 기준 KRW 결제 주문 수는 6건입니다.", "저장 집계 기준 KRW 순매출은 6,000원입니다.",
        "저장 집계 기준 KRW 직전 기간 대비 순매출 증감액은 -1,000원입니다.");

    @Autowired
    private JobRepositoryPort jobs;

    @Autowired
    private JobSystemObservationReadProcessor observations;

    @Autowired
    private SalesReportAiSummaryJobProcessor handler;

    @Autowired
    private SalesReportSummaryProcessor summaries;

    @Autowired
    private SalesReportStoreProcessor store;

    @Autowired
    private SalesReportAdminUseCase admin;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper mapper;

    @MockitoBean
    private SalesReportAiSummaryPort ai;

    @BeforeEach
    void clear() {
        jdbcTemplate.update("delete from operations.job");
        jdbcTemplate.update("delete from operations.sales_report");
        when(ai.select(anyList(), anyLong())).thenReturn(SELECTED);
    }

    @Test
    @DisplayName("집계가 끝난 매출 0인 날이 있는 리포트를 요약하고, 집계 작업 이력이 사라진 뒤에도 같은 요약을 보여준다")
    void summarizesAndKeepsShowingAfterTheHistoryIsGone() {
        insert(aggregate(1, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT, WEEK_RESULT));
        saveReport(REPORT_STARTED_AT);

        String result = summarize();
        assertThat(mapper.readTree(result).path("version").stringValue()).isEqualTo("v2");
        insert(finished(CHILD_ID, SalesReportSummaryProcessor.TYPE, SalesReportSummaryProcessor.dedupKey(PARENT_ID), null, REPORT_STARTED_AT,
            REPORT_STARTED_AT.plusSeconds(60), result));
        assertThat(admin.getReport(REPORT_ID).aiSummary().lines()).containsExactlyElementsOf(LINES);

        assertThat(jdbcTemplate.update("delete from operations.job where type = ?", AGGREGATE)).isEqualTo(1);
        assertThat(admin.getReport(REPORT_ID).aiSummary().lines()).containsExactlyElementsOf(LINES);
    }

    @Test
    @DisplayName("집계 이력이 없으면 외부 모델을 부르지 않는다")
    void skipsAiWithoutAggregateHistory() {
        saveReport(REPORT_STARTED_AT);

        assertThat(summarize()).isNull();
        verifyNoInteractions(ai);
    }

    @ParameterizedTest
    @CsvSource({"2026-11-29T22:29:59.999Z, true", "2026-11-29T22:30:00Z, false", "2026-11-29T22:30:00.001Z, false"})
    @DisplayName("리포트 작업이 시작하기 전에 끝난 집계만 근거다")
    void requiresTheAggregateToFinishBeforeTheReportStarted(Instant finishedAt, boolean summarized) {
        insert(aggregate(1, AGGREGATE_STARTED_AT, finishedAt, WEEK_RESULT));
        saveReport(REPORT_STARTED_AT);

        assertSummarized(summarized);
    }

    @ParameterizedTest
    @CsvSource({"2026-11-25T14:59:59.999Z, false", "2026-11-25T15:00:00Z, true"})
    @DisplayName("그날이 끝나기 전에 시작한 집계는 근거가 아니다")
    void requiresTheAggregateToStartAfterTheDayEnded(Instant startedAt, boolean summarized) {
        insert(aggregate(1, startedAt, startedAt.plusSeconds(5), WEDNESDAY_RESULT));
        saveReport(REPORT_STARTED_AT);

        assertSummarized(summarized);
    }

    @ParameterizedTest
    @CsvSource({"7, true", "6, false"})
    @DisplayName("직전 기간에 기록이 없는 날이 있으면 직전 기간 전체를 집계한 이력이 있을 때만 비교 후보를 모델에 준다")
    void comparesOnlyWhenTheWholePreviousPeriodWasAggregated(int previousAggregatedDays, boolean compared) {
        SalesReportPeriod previous = WEEK.previous();
        LocalDate aggregatedUntil = previous.startDate().plusDays(previousAggregatedDays - 1L);
        insert(aggregate(1, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT, WEEK_RESULT), aggregate(2, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT,
            aggregateResult(previous.startDate(), aggregatedUntil, previousAggregatedDays)));
        saveReport(REPORT_STARTED_AT, previous.dates().subList(1, 7));
        when(ai.select(anyList(), anyLong())).thenReturn(List.of("KRW_ORDER_COUNT", "KRW_NET_AMOUNT", compared ? "KRW_NET_AMOUNT_CHANGE"
            : "KRW_GROSS_AMOUNT"));

        String result = summarize();

        assertThat(summaries.readResult(PARENT_ID, REPORT_ID, result)).get()
            .satisfies(stored -> assertThat(stored.zeroSales()).isEqualTo(new SalesReportZeroSales(List.of(WEDNESDAY), compared)));
        insert(finished(CHILD_ID, SalesReportSummaryProcessor.TYPE, SalesReportSummaryProcessor.dedupKey(PARENT_ID), null, REPORT_STARTED_AT,
            REPORT_STARTED_AT.plusSeconds(60), result));
        assertThat(admin.getReport(REPORT_ID).aiSummary().lines()).hasSize(3);
        verify(ai).select(argThat(candidates -> compared == candidates.stream().anyMatch(candidate -> candidate.id().equals("KRW_NET_AMOUNT_CHANGE"))),
            anyLong());
    }

    @Test
    @DisplayName("앞선 시도가 저장한 스냅숏을 재사용한 리포트 작업은 요약하지 않는다")
    void skipsAReportReusedFromAnEarlierAttempt() {
        insert(aggregate(1, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT, WEEK_RESULT));
        saveReport(REPORT_STARTED_AT.minusSeconds(1));

        assertSummarized(false);
    }

    @Test
    @DisplayName("기준 시각 전에 끝나고 결과가 있는 같은 종류의 시스템 성공만 ID 내림차순으로 128건까지 읽는다")
    void readsRecentSystemCompletionsOnly() {
        LongStream.rangeClosed(1, 130).forEach(id -> insert(aggregate(id, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT, WEEK_RESULT)));
        insert(aggregate(201, AGGREGATE_STARTED_AT, REPORT_STARTED_AT, WEEK_RESULT),
            finished(202, AGGREGATE, null, 7L, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT, WEEK_RESULT),
            finished(203, "OTHER_JOB", null, null, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT, WEEK_RESULT),
            aggregate(204, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT, null),
            Job.register(205, AGGREGATE, "{}", null, null, 0, AGGREGATE_STARTED_AT, 1).cancel(AGGREGATE_FINISHED_AT));
        // 상태 조건을 독립적으로 확인하도록 취소 행에도 결과를 넣는다.
        jdbcTemplate.update("update operations.job set result_json = ? where id = ?", WEEK_RESULT, 205);

        List<JobSystemCompletion> completions = transactions.execute(status -> observations.findRecentCompletions(AGGREGATE, REPORT_STARTED_AT));

        assertThat(completions).extracting(JobSystemCompletion::jobId)
            .containsExactlyElementsOf(LongStream.rangeClosed(3, 130).map(offset -> 133 - offset).boxed().toList());
        assertThat(completions.getFirst()).isEqualTo(new JobSystemCompletion(130, AGGREGATE_STARTED_AT, AGGREGATE_FINISHED_AT, WEEK_RESULT));
    }

    private void assertSummarized(boolean summarized) {
        String result = summarize();
        if (summarized) {
            assertThat(summaries.readResult(PARENT_ID, REPORT_ID, result)).get().satisfies(stored -> assertThat(stored.lines()).isEqualTo(LINES));
        } else {
            assertThat(result).isNull();
            verifyNoInteractions(ai);
        }
    }

    private String summarize() {
        JobExecution execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(CHILD_ID);
        when(execution.payloadJson()).thenReturn(summaries.jobRequest(PARENT_ID).payloadJson());
        return handler.execute(execution).resultJson();
    }

    /** 수요일에 기록이 없는 주간 리포트와 그것을 만든 리포트 작업. */
    private void saveReport(Instant generatedAt) {
        saveReport(generatedAt, WEEK.previous().dates());
    }

    private void saveReport(Instant generatedAt, List<LocalDate> previousDates) {
        var current = WEEK.dates().stream().filter(date -> !date.equals(WEDNESDAY)).map(SalesReportAiSummaryZeroSalesH2Test::summary).toList();
        var previous = previousDates.stream().map(SalesReportAiSummaryZeroSalesH2Test::summary).toList();
        var content = SalesReportContent.assemble(WEEK, ZoneId.of("Asia/Seoul"),
            new SalesDailyRowsQueryResult(current, List.of(), List.of(), List.of()), previous, true);
        assertThat(content.missingDates()).containsExactly("2026-11-25");
        store.save(new SalesReport(REPORT_ID, WEEK, SalesReport.Source.SCHEDULED, PARENT_ID, "v2", mapper.writeValueAsString(content), generatedAt), true);
        insert(finished(PARENT_ID, SalesReportJobProcessor.TYPE, null, null, REPORT_STARTED_AT, REPORT_STARTED_AT.plusSeconds(10),
            "{\"reportId\":\"" + REPORT_ID + "\"}"));
    }

    private void insert(Job... rows) {
        transactions.executeWithoutResult(status -> List.of(rows).forEach(jobs::insert));
    }

    private static Job aggregate(long id, Instant startedAt, Instant finishedAt, String resultJson) {
        return finished(id, AGGREGATE, null, null, startedAt, finishedAt, resultJson);
    }

    private static Job finished(long id, String type, String key, Long memberId, Instant startedAt, Instant finishedAt, String resultJson) {
        return Job.register(id, type, "{}", key, memberId, 0, startedAt, 1).claim("zero-sales-test-worker", startedAt, Duration.ofMinutes(1))
            .succeed(resultJson, finishedAt);
    }

    private static String aggregateResult(LocalDate from, LocalDate to, int processedDays) {
        return "{\"processedDays\":%d,\"truncatedDays\":0,\"fromDate\":\"%s\",\"toDate\":\"%s\"}".formatted(processedDays, from, to);
    }

    private static SalesDailyRowsQueryResult.Summary summary(LocalDate date) {
        return new SalesDailyRowsQueryResult.Summary(date, "KRW", "DOMESTIC", 1, 1000, 0, 1000, 0, 0, "v1");
    }
}
