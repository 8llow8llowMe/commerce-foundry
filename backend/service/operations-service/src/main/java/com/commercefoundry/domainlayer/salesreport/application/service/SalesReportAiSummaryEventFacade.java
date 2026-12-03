package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAiSummaryEventUseCase;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SalesReportAiSummaryEventFacade implements SalesReportAiSummaryEventUseCase {

    private final JobRegistrationProcessor jobs;
    private final SalesReportSummaryProcessor summaries;

    /** 커밋된 부모를 새 트랜잭션에서 잠근 뒤 최신 자식 작업의 등록 이력을 확인한다. */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED, timeout = 5)
    public void registerAfterSuccess(long parentJobId) {
        if (summaries.enabled()) {
            jobs.registerOnceAfterSuccess(parentJobId, SalesReportJobProcessor.TYPE, summaries.jobRequest(parentJobId));
        }
    }
}
