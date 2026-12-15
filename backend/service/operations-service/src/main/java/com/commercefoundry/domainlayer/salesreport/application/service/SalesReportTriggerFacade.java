package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobSchedulePlannerProcessor;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportTriggerProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 등록은 planner 락 안에서 커밋돼야 해 트랜잭션을 걸지 않는다({@link JobSchedulePlannerProcessor#registerOnce}). */
@Service
@RequiredArgsConstructor
public class SalesReportTriggerFacade implements SalesReportTriggerUseCase {

    private final SalesReportTriggerProcessor trigger;
    private final JobSchedulePlannerProcessor jobPlanner;

    @Override
    public Registration trigger(Instant referenceAt, SalesReportPeriod.Type periodType) {
        return jobPlanner.registerOnce(trigger.scheduledRequest(referenceAt, periodType))
            .map(created -> created ? Registration.REGISTERED : Registration.ALREADY_REGISTERED)
            .orElse(Registration.BUSY);
    }
}
