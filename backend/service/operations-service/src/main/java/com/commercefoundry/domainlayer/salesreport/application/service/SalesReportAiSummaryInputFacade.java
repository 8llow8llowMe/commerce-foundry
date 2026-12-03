package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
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

    @Transactional(readOnly = true)
    public Optional<SalesReport> findReport(long parentJobId) {
        return jobs.findById(parentJobId)
            .filter(parent -> SalesReportJobProcessor.TYPE.equals(parent.type()) && parent.status() == JobStatus.SUCCEEDED)
            .flatMap(parent -> store.findForJobResult(parentJobId, parent.resultJson()));
    }
}
