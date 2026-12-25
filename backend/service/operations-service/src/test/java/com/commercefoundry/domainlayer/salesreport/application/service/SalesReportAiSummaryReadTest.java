package com.commercefoundry.domainlayer.salesreport.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobSystemObservationReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.presenter.SalesReportAdminPresenter;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryInput;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportAdminProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportZeroSalesProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class SalesReportAiSummaryReadTest {

    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    private static final LocalDate DATE = LocalDate.of(2026, 11, 28);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final long PARENT_ID = 102;
    private static final long REPORT_ID = 101;
    private static final String DEDUP_KEY = SalesReportSummaryProcessor.dedupKey(PARENT_ID);
    private static final String RESULT = """
        {"currencies":[{"currency":"KRW","totals":{"orderCount":3,"grossAmount":3000,"refundedAmount":1000,"netAmount":2000}}],
          "missingDates":[],"previousMissingDateCount":1,"notices":[]}
        """;
    private static final List<SalesReportSummaryFact> FACTS = List.of(
        SalesReportSummaryFact.numbersOnly("A", "저장 집계 기준 KRW 결제 주문 수는 3건입니다."),
        SalesReportSummaryFact.numbersOnly("B", "저장 집계 기준 KRW 결제 금액은 3,000원입니다."),
        SalesReportSummaryFact.numbersOnly("C", "저장 집계 기준 KRW 순매출은 2,000원입니다."));

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final JobContextReadProcessor jobs = mock(JobContextReadProcessor.class);
    private final JobSystemObservationReadProcessor observations = mock(JobSystemObservationReadProcessor.class);
    private final SalesReportRepositoryPort reports = mock(SalesReportRepositoryPort.class);
    private final SalesReportStoreProcessor store = new SalesReportStoreProcessor(reports, mapper);

    @Test
    void attachesOnlyMatchingCompletedSummaryAndPreservesStoredReportData() {
        SalesReportSummaryProcessor summaries = new SalesReportSummaryProcessor(mapper, true);
        var facade = adminFacade(summaries);
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(PARENT_ID)));
        String wrongReport = savedSummary(summaries, REPORT_ID + 1);
        String correctReport = savedSummary(summaries, REPORT_ID);
        when(jobs.findSucceededSystemResult(SalesReportSummaryProcessor.TYPE, DEDUP_KEY))
            .thenReturn(Optional.empty(), Optional.of(summaryResult(wrongReport)), Optional.of(summaryResult(correctReport)));
        when(jobs.findSucceededResult(PARENT_ID, "SALES_REPORT")).thenReturn(Optional.of(parentJobResult(REPORT_ID)));

        assertThat(facade.getReport(REPORT_ID).aiSummary()).isNull();
        assertThat(facade.getReport(REPORT_ID).aiSummary()).isNull();
        verify(jobs, never()).findSucceededResult(PARENT_ID, "SALES_REPORT");

        var detail = facade.getReport(REPORT_ID);
        assertThat(detail.aiSummary().lines()).containsExactlyElementsOf(FACTS.stream().map(SalesReportSummaryFact::text).toList());
        assertThat(detail.result()).isEqualTo(mapper.readTree(RESULT));
    }

    @Test
    void keepsExistingDetailWhenOptionalReadFails() {
        var facade = adminFacade(new SalesReportSummaryProcessor(mapper, true));
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(PARENT_ID)));
        when(jobs.findSucceededSystemResult(SalesReportSummaryProcessor.TYPE, DEDUP_KEY)).thenThrow(new IllegalStateException());

        var detail = facade.getReport(REPORT_ID);
        assertThat(detail.aiSummary()).isNull();
        assertThat(detail.result()).isEqualTo(mapper.readTree(RESULT));
    }

    @Test
    void readsExistingSummaryWhenGenerationIsDisabled() {
        var summaries = new SalesReportSummaryProcessor(mapper, false);
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(PARENT_ID)));
        when(jobs.findSucceededSystemResult(SalesReportSummaryProcessor.TYPE, DEDUP_KEY))
            .thenReturn(Optional.of(summaryResult(savedSummary(summaries, REPORT_ID))));
        when(jobs.findSucceededResult(PARENT_ID, "SALES_REPORT")).thenReturn(Optional.of(parentJobResult(REPORT_ID)));

        assertThat(adminFacade(summaries).getReport(REPORT_ID).aiSummary()).isNotNull();
    }

    @Test
    void omitsSummaryWhenParentIsNotSuccessfulOrPointsToAnotherReport() {
        var summaries = new SalesReportSummaryProcessor(mapper, true);
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(PARENT_ID)));
        when(jobs.findSucceededSystemResult(SalesReportSummaryProcessor.TYPE, DEDUP_KEY))
            .thenReturn(Optional.of(summaryResult(savedSummary(summaries, REPORT_ID))));
        when(jobs.findSucceededResult(PARENT_ID, "SALES_REPORT"))
            .thenReturn(Optional.empty(), Optional.of(parentJobResult(REPORT_ID + 1)));

        assertThat(adminFacade(summaries).getReport(REPORT_ID).aiSummary()).isNull();
        assertThat(adminFacade(summaries).getReport(REPORT_ID).aiSummary()).isNull();
    }

    @Test
    void omitsSummaryWhenStoredLineNoLongerMatchesTheReportSnapshot() {
        var summaries = new SalesReportSummaryProcessor(mapper, true);
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(PARENT_ID)));
        String saved = savedSummary(summaries, REPORT_ID);
        String wrongAmount = saved.replace("2,000원", "9,000원");
        String inventedText = saved.replace("KRW 순매출은 2,000원입니다.", "KRW 임의 문구입니다.");
        when(jobs.findSucceededSystemResult(SalesReportSummaryProcessor.TYPE, DEDUP_KEY))
            .thenReturn(Optional.of(summaryResult(wrongAmount)), Optional.of(summaryResult(inventedText)));

        var facade = adminFacade(summaries);
        assertThat(facade.getReport(REPORT_ID).aiSummary()).isNull();
        assertThat(facade.getReport(REPORT_ID).aiSummary()).isNull();
        verify(jobs, never()).findSucceededResult(PARENT_ID, "SALES_REPORT");
    }

    @Test
    void omitsTheWholeSummaryWhenTheStoredProductNameDiffers() {
        String snapshot = """
            {"currencies":[{"currency":"KRW","totals":{"orderCount":3,"grossAmount":3000,"refundedAmount":1000,"netAmount":2000},
              "topProducts":[{"rank":1,"productId":"7","productName":"합성상품","quantity":2,"lineAmount":2500,"orderCount":2}]}],
              "missingDates":[],"truncatedDates":[],"previousMissingDateCount":0,"notices":[]}
            """;
        var summaries = new SalesReportSummaryProcessor(mapper, true);
        var facts = summaries.facts(report(PARENT_ID, snapshot), SalesReportZeroSales.NONE);
        String saved = summaries.writeResult(PARENT_ID, REPORT_ID, facts, List.of("KRW_TOP_PRODUCT", "KRW_ORDER_COUNT", "KRW_NET_AMOUNT"),
            SalesReportZeroSales.NONE).orElseThrow();
        when(jobs.findSucceededSystemResult(SalesReportSummaryProcessor.TYPE, DEDUP_KEY)).thenReturn(Optional.of(summaryResult(saved)));
        when(jobs.findSucceededResult(PARENT_ID, "SALES_REPORT")).thenReturn(Optional.of(parentJobResult(REPORT_ID)));
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(PARENT_ID, snapshot)),
            Optional.of(report(PARENT_ID, snapshot.replace("합성상품", "다른상품"))));

        assertThat(adminFacade(summaries).getReport(REPORT_ID).aiSummary().lines()).first()
            .isEqualTo("저장 집계 기준 KRW 상품 주문 금액(환불 차감 전) 1위는 ‘합성상품’(2개, 2,500원)입니다.");
        assertThat(adminFacade(summaries).getReport(REPORT_ID).aiSummary()).isNull();
    }

    @Test
    void skipsAggregateHistoryWhenNoDayIsMissing() {
        var facade = inputFacade();
        var complete = report(PARENT_ID, RESULT.replace("\"previousMissingDateCount\":1", "\"previousMissingDateCount\":0"));
        when(jobs.findById(PARENT_ID)).thenReturn(Optional.of(succeeded(parent("SALES_REPORT"))));
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(complete));

        assertThat(facade.findInput(PARENT_ID)).contains(new SalesReportSummaryInput(complete, SalesReportZeroSales.NONE));
        verifyNoInteractions(observations);
    }

    @Test
    void skipsOptionalReadWhenTheReportHasNoJob() {
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(null)));

        assertThat(adminFacade(new SalesReportSummaryProcessor(mapper, true)).getReport(REPORT_ID).aiSummary()).isNull();
        verifyNoInteractions(jobs);
    }

    @Test
    void readsOnlyReportOwnedByTheSuccessfulSalesReportParent() {
        var facade = inputFacade();
        Job queued = parent("SALES_REPORT");
        when(jobs.findById(PARENT_ID)).thenReturn(Optional.of(queued), Optional.of(succeeded(parent("OTHER_JOB"))), Optional.of(succeeded(queued)));
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(PARENT_ID + 1)), Optional.of(report(PARENT_ID)));

        assertThat(facade.findInput(PARENT_ID)).isEmpty();
        assertThat(facade.findInput(PARENT_ID)).isEmpty();
        verifyNoInteractions(reports);
        assertThat(facade.findInput(PARENT_ID)).isEmpty();
        assertThat(facade.findInput(PARENT_ID)).contains(new SalesReportSummaryInput(report(PARENT_ID), SalesReportZeroSales.NONE));
        // 직전 기간에 기록이 없는 날이 있어 한 번 읽었다. 근거가 없으면 요약은 비교 없이 진행한다.
        verify(observations).findRecentCompletions("SALES_DAILY_AGGREGATE", NOW);
    }

    private SalesReportAiSummaryInputFacade inputFacade() {
        return new SalesReportAiSummaryInputFacade(jobs, store, observations,
            new SalesReportZeroSalesProcessor(new SalesReportProperties(true, SEOUL, null, true), mapper));
    }

    private SalesReportAdminFacade adminFacade(SalesReportSummaryProcessor summaries) {
        return new SalesReportAdminFacade(mock(SalesReportAdminProcessor.class), store, mock(JobRegistrationProcessor.class), jobs, summaries,
            new SalesReportAdminPresenter());
    }

    private static String savedSummary(SalesReportSummaryProcessor summaries, long reportId) {
        return summaries.writeResult(PARENT_ID, reportId, FACTS, FACTS.stream().map(SalesReportSummaryFact::id).toList(),
            SalesReportZeroSales.NONE).orElseThrow();
    }

    private static SalesReport report(Long jobId) {
        return report(jobId, RESULT);
    }

    private static SalesReport report(Long jobId, String resultJson) {
        return new SalesReport(REPORT_ID, SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, DATE), SalesReport.Source.SCHEDULED, jobId,
            "v2", resultJson, NOW);
    }

    private static Job parent(String type) {
        return Job.register(PARENT_ID, type, "{}", null, null, 0, NOW, 1);
    }

    private static Job succeeded(Job job) {
        return job.claim("worker", NOW, Duration.ofMinutes(1)).succeed(parentResult(REPORT_ID), NOW);
    }

    private static JobSucceededResult summaryResult(String json) {
        return new JobSucceededResult(SalesReportSummaryProcessor.TYPE, json);
    }

    private static JobSucceededResult parentJobResult(long reportId) {
        return new JobSucceededResult("SALES_REPORT", parentResult(reportId));
    }

    private static String parentResult(long reportId) {
        return "{\"reportId\":\"" + reportId + "\"}";
    }
}
