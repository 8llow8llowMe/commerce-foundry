package com.commercefoundry.domainlayer.visitanalytics.application.port.out.query;

import java.time.LocalDate;

public record VisitDailyViewsQueryResult(LocalDate day, long views) {
}
