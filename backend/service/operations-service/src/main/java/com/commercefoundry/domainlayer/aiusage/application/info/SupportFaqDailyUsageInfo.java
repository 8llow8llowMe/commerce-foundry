package com.commercefoundry.domainlayer.aiusage.application.info;

import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.DailyCost;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

public record SupportFaqDailyUsageInfo(LocalDate from, LocalDate to, ZoneId zone, Instant asOf, List<DailyCost> groups) {
}
