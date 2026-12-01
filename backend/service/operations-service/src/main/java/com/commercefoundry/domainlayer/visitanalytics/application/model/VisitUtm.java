package com.commercefoundry.domainlayer.visitanalytics.application.model;

/** 검증된 유입 태그 값. 생략된 값은 null 로 유지한다. */
public record VisitUtm(String source, String medium, String campaign) {

    public static VisitUtm ofNullable(String source, String medium, String campaign) {
        return source == null && medium == null && campaign == null ? null : new VisitUtm(source, medium, campaign);
    }
}
