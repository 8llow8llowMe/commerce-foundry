package com.commercefoundry.domainlayer.contributionmargin.application.exception;

public final class ContributionMarginReportValidationMessage {

    public static final String UUID_PATTERN = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    public static final String REQUEST_KEY = "CONTRIBUTION_MARGIN_103:Idempotency-Key는 UUID 형식이어야 합니다.";

    public static final String REPORT_ID = "CONTRIBUTION_MARGIN_104:리포트 식별자는 양수여야 합니다.";

    private ContributionMarginReportValidationMessage() {
    }
}
