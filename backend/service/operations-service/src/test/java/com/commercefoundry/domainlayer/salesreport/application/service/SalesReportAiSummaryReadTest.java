package com.commercefoundry.domainlayer.salesreport.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.presenter.SalesReportAdminPresenter;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportAdminProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class SalesReportAiSummaryReadTest {

    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    private static final LocalDate DATE = LocalDate.of(2026, 11, 28);
    private static final long PARENT_ID = 102;
    private static final long REPORT_ID = 101;
    private static final String DEDUP_KEY = SalesReportSummaryProcessor.dedupKey(PARENT_ID);
    private static final String RESULT = """
        {"currencies":[{"currency":"KRW","totals":{"orderCount":3,"grossAmount":3000,"refundedAmount":1000,"netAmount":2000}}],
          "missingDates":[],"previousMissingDateCount":1,"notices":[]}
        """;
    private static final List<SalesReportSummaryFact> FACTS = List.of(
        new SalesReportSummaryFact("A", "저장 집계 기준 KRW 결제 주문 수는 3건입니다."),
        new SalesReportSummaryFact("B", "저장 집계 기준 KRW 결제 금액은 3,000원입니다."),
        new SalesReportSummaryFact("C", "저장 집계 기준 KRW 순매출은 2,000원입니다."));

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final JobContextReadProcessor jobs = mock(JobContextReadProcessor.class);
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
    void skipsOptionalReadWhenTheReportHasNoJob() {
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(null)));

        assertThat(adminFacade(new SalesReportSummaryProcessor(mapper, true)).getReport(REPORT_ID).aiSummary()).isNull();
        verifyNoInteractions(jobs);
    }

    @Test
    void readsOnlyReportOwnedByTheSuccessfulSalesReportParent() {
        var facade = new SalesReportAiSummaryInputFacade(jobs, store);
        Job queued = parent("SALES_REPORT");
        when(jobs.findById(PARENT_ID)).thenReturn(Optional.of(queued), Optional.of(succeeded(parent("OTHER_JOB"))), Optional.of(succeeded(queued)));
        when(reports.findById(REPORT_ID)).thenReturn(Optional.of(report(PARENT_ID + 1)), Optional.of(report(PARENT_ID)));

        assertThat(facade.findReport(PARENT_ID)).isEmpty();
        assertThat(facade.findReport(PARENT_ID)).isEmpty();
        verifyNoInteractions(reports);
        assertThat(facade.findReport(PARENT_ID)).isEmpty();
        assertThat(facade.findReport(PARENT_ID)).contains(report(PARENT_ID));
    }

    private SalesReportAdminFacade adminFacade(SalesReportSummaryProcessor summaries) {
        return new SalesReportAdminFacade(mock(SalesReportAdminProcessor.class), store, mock(JobRegistrationProcessor.class), jobs, summaries,
            new SalesReportAdminPresenter());
    }

    private static String savedSummary(SalesReportSummaryProcessor summaries, long reportId) {
        return summaries.writeResult(PARENT_ID, reportId, FACTS, FACTS.stream().map(SalesReportSummaryFact::id).toList()).orElseThrow();
    }

    private static SalesReport report(Long jobId) {
        return new SalesReport(REPORT_ID, SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, DATE), SalesReport.Source.SCHEDULED, jobId,
            "v2", RESULT, NOW);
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
