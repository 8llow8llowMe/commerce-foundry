package com.commercefoundry.domainlayer.visitanalytics.application.port.out.query;

/** 국가를 확인하지 못한 유입의 countryCode는 null이다. */
public record VisitCountryVisitsQueryResult(String countryCode, long visits) {
}
