package com.commercefoundry.domainlayer.contributionmargin.application.info;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot.ProductRow;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Totals;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

public record ContributionMarginReportDetailInfo(
    long reportId, int version, Instant generatedAt, Instant from, Instant to, CurrencyCode currency, List<CurrencyInfo> currencies
) {

    public record CurrencyInfo(CurrencyCode currency, Totals totals, List<ProductRow> salesRanking, List<ProductRow> marginRanking) {
    }
}
