package com.commercefoundry.domainlayer.visitanalytics.application.port.in;

public interface VisitAnalyticsRetentionSchedulerUseCase {

    void purgeExpiredData();

    void purgeExpiredCountryAggregates();
}
