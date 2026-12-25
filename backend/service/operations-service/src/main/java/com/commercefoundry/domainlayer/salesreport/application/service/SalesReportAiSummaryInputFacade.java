package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobSystemObservationReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryInput;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesDailyAggregateJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportZeroSalesProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 요약 원천을 짧은 읽기 트랜잭션에서 확정하고, 이후 트랜잭션 밖에서 AI를 호출한다. */
@Service
@RequiredArgsConstructor
public class SalesReportAiSummaryInputFacade {

    private final JobContextReadProcessor jobs;
    private final SalesReportStoreProcessor store;
    private final JobSystemObservationReadProcessor observations;
    private final SalesReportZeroSalesProcessor zeroSales;

    @Transactional(readOnly = true)
    public Optional<SalesReportSummaryInput> findInput(long parentJobId) {
        return jobs.findById(parentJobId)
            .filter(parent -> SalesReportJobProcessor.TYPE.equals(parent.type()) && parent.status() == JobStatus.SUCCEEDED)
            .flatMap(parent -> store.findForJobResult(parentJobId, parent.resultJson())
                .map(report -> new SalesReportSummaryInput(report, confirmZeroSales(report, parent.startedAt()))));
    }

    private SalesReportZeroSales confirmZeroSales(SalesReport report, Instant reportJobStartedAt) {
        return zeroSales.findUnexplainedDays(report, reportJobStartedAt)
            .map(missing -> zeroSales.confirm(report.period(), missing,
                observations.findRecentCompletions(SalesDailyAggregateJobProcessor.TYPE, reportJobStartedAt)))
            .orElse(SalesReportZeroSales.NONE);
    }
}
