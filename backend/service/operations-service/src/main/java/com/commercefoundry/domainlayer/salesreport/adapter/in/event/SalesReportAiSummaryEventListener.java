package com.commercefoundry.domainlayer.salesreport.adapter.in.event;

import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAiSummaryEventUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@ConditionalOnProperty(name = "operations.sales-report.ai-summary-enabled", havingValue = "true")
@RequiredArgsConstructor
public class SalesReportAiSummaryEventListener {

    private static final String SALES_REPORT_JOB_TYPE = "SALES_REPORT";

    private final SalesReportAiSummaryEventUseCase useCase;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onFinished(JobFinishedEvent event) {
        if (event.status() != JobStatus.SUCCEEDED || !SALES_REPORT_JOB_TYPE.equals(event.type())) {
            return;
        }
        try {
            useCase.registerAfterSuccess(event.jobId());
        } catch (RuntimeException ignored) {
            log.warn("sales report ai summary registration failed. parentJobId={}", event.jobId());
        }
    }
}
