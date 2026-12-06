package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobSchedulePlannerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class SalesReportTriggerFacade implements SalesReportTriggerUseCase {

    private static final String DEDUP_KEY_PREFIX = "sales-report:scheduled:";

    private final SalesReportProperties properties;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final JobSchedulePlannerProcessor jobPlanner;

    @Override
    public Registration trigger(Instant referenceAt, SalesReportPeriod.Type periodType) {
        if (!properties.enabled()) {
            throw new SalesReportException(SalesReportErrorCode.DISABLED);
        }
        LocalDate referenceDate = referenceAt.atZone(properties.zone()).toLocalDate();
        SalesReportPeriod period = SalesReportPeriod.latestFinished(periodType, referenceDate);
        LocalDate today = LocalDate.now(clock.withZone(properties.zone()));
        if (!period.isFinishedBefore(today)) {
            throw new SalesReportException(SalesReportErrorCode.PERIOD_NOT_FINISHED);
        }

        var payload = mapper.createObjectNode();
        payload.put("period", period.type().name());
        payload.put("date", period.startDate().toString());
        String dedupKey = DEDUP_KEY_PREFIX + period.type().name() + ":" + period.startDate();
        JobRequest request = new JobRequest(SalesReportJobProcessor.TYPE, mapper.writeValueAsString(payload), dedupKey, null, 0, null);
        return jobPlanner.registerOnce(request)
            .map(created -> created ? Registration.REGISTERED : Registration.ALREADY_REGISTERED)
            .orElse(Registration.BUSY);
    }
}
