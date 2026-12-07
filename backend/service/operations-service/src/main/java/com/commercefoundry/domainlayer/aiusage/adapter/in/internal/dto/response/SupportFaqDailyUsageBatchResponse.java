package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse.Group;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record SupportFaqDailyUsageBatchResponse(String zone, List<Day> days, List<Group> groups) {

    public record Day(LocalDate calledDate, Instant asOf) {
    }
}
