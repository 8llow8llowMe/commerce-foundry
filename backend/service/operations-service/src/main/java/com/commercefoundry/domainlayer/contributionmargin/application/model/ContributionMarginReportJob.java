package com.commercefoundry.domainlayer.contributionmargin.application.model;

/** 작업 등록·실행과 고정 증거가 함께 쓰는 리포트 작업의 종류와 payload 버전. */
public final class ContributionMarginReportJob {

    public static final String TYPE = "CONTRIBUTION_MARGIN_REPORT";
    public static final int PAYLOAD_VERSION = 1;

    private ContributionMarginReportJob() {
    }
}
