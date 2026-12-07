package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record SupportFaqDailyUsageResponse(LocalDate from, LocalDate to, String zone, Instant asOf, List<Group> groups) {

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Group(
        LocalDate calledDate,
        String feature,
        String provider,
        String model,
        String costCurrency,
        Tokens measuredTokens,
        Long settledCostMicros,
        Long measuredCostMicros,
        Long estimatedSettledCostMicros,
        Long pendingEstimateMicros
    ) {
    }

    public record Tokens(long inputTokens, long outputTokens, long cacheCreationInputTokens, long cacheReadInputTokens) {
    }
}
