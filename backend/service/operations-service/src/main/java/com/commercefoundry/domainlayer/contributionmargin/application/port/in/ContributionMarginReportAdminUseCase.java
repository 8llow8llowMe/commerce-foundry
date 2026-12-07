package com.commercefoundry.domainlayer.contributionmargin.application.port.in;

import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportAcceptedResponse;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;

public interface ContributionMarginReportAdminUseCase {

    ContributionMarginReportAcceptedResponse register(long memberId, String requestKey, Instant from, Instant to, CurrencyCode currency);
}
