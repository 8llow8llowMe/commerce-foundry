package com.commercefoundry.domainlayer.visitanalytics.application.port.out.query;

public record VisitUtmVisitsQueryResult(String source, String medium, String campaign, long visits) {
}
