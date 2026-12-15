package com.commercefoundry.domainlayer.visitanalytics.application.service;

import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitAnalyticsRetentionSchedulerUseCase;
import com.commercefoundry.domainlayer.visitanalytics.application.service.processor.VisitAnalyticsProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class VisitAnalyticsRetentionSchedulerFacade implements VisitAnalyticsRetentionSchedulerUseCase {

    private final VisitAnalyticsProcessor processor;

    @Override
    public void purgeExpiredData() {
        processor.purgeExpiredData();
    }

    @Override
    public void purgeExpiredCountryAggregates() {
        processor.purgeExpiredCountryAggregates();
    }
}
