package com.commercefoundry.domainlayer.salesreport.adapter.in.event;

import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportReadyEventUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@RequiredArgsConstructor
public class SalesReportReadyEventListener {

    private final SalesReportReadyEventUseCase useCase;
    private final ApplicationEventPublisher events;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onFinished(JobFinishedEvent event) {
        if (event.status() != JobStatus.SUCCEEDED || !"SALES_REPORT".equals(event.type()) || event.requestedByMemberId() != null) {
            return;
        }
        try {
            useCase.findAfterSuccess(event.jobId()).ifPresent(events::publishEvent);
        } catch (RuntimeException ignored) {
            log.warn("sales report ready event failed. jobId={}", event.jobId());
        }
    }
}
