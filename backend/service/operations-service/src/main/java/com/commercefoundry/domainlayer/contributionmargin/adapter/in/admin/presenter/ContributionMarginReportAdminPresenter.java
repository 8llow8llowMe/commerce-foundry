package com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportAcceptedResponse;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
public class ContributionMarginReportAdminPresenter {

    public ContributionMarginReportAcceptedResponse accepted(long jobId, Instant from, Instant to, CurrencyCode currency) {
        return new ContributionMarginReportAcceptedResponse(Long.toString(jobId), from, to, currency == null ? null : currency.name());
    }
}
