package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobSystemObservationReadProcessor;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportObservationResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.presenter.SalesReportAdminPresenter;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportRemoteFailure;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSchedule;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportObservationAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesDailyAggregateJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportAdminProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportObservationProcessor;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SalesReportObservationAdminFacade implements SalesReportObservationAdminUseCase {

    private final SalesReportAdminProcessor admin;
    private final SalesReportObservationProcessor observation;
    private final JobSystemObservationReadProcessor jobs;
    private final SalesReportAdminPresenter presenter;

    /** 두 컨텍스트의 저장 근거를 같은 읽기 스냅숏에서 판정한다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public SalesReportObservationResponse observe(SalesReportPeriodUnit periodUnit, LocalDate date) {
        var period = admin.resolveCompletedPeriod(periodUnit.toDomain(), date);
        var info = observation.findScheduledSnapshot(period)
            .or(() -> observation.findUnresolvedSourceFailure(period, jobs.findRecentOutcomes(
                SalesDailyAggregateJobProcessor.TYPE, SalesReportRemoteFailure.Code.SALES_REPORT_SOURCE_UNAVAILABLE.name())))
            .orElseGet(() -> observation.classifyScheduledJob(period,
                jobs.findLatestByDedupKey(SalesReportJobProcessor.TYPE, SalesReportSchedule.dedupKey(period))));
        return presenter.toObservationResponse(info);
    }
}
