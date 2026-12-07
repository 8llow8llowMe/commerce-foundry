package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportReadyEventUseCase;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportGeneratedEvent;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SalesReportReadyEventFacade implements SalesReportReadyEventUseCase {

    private final JobContextReadProcessor jobs;
    private final SalesReportStoreProcessor store;

    /** 종료를 커밋한 트랜잭션과 분리해 확정 결과가 가리키는 정기 리포트를 확인한다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<SalesReportGeneratedEvent> findAfterSuccess(long jobId) {
        return jobs.findById(jobId)
            .filter(job -> SalesReportJobProcessor.TYPE.equals(job.type()) && job.status() == JobStatus.SUCCEEDED && job.requestedByMemberId() == null)
            .flatMap(job -> store.findForJobResult(jobId, job.resultJson()))
            .filter(report -> report.source() == SalesReport.Source.SCHEDULED)
            .map(report -> new SalesReportGeneratedEvent(report.id(), jobId, report.period(), report.source()));
    }
}
