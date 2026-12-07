package com.commercefoundry.domainlayer.contributionmargin.application.exception;

import lombok.Getter;

@Getter
public class ContributionMarginReportException extends RuntimeException {

    private final ContributionMarginReportErrorCode errorCode;

    public ContributionMarginReportException(ContributionMarginReportErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}
