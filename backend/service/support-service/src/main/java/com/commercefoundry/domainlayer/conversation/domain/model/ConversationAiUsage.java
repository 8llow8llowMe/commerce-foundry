package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.List;

public record ConversationAiUsage(Status status, List<Group> groups) {

    public enum Status {
        NOT_AGGREGATED, UNAVAILABLE, UNOBSERVED, OBSERVED
    }

    public record Group(
        String feature, String provider, String model, String costCurrency, Tokens measuredTokens,
        Long settledCostMicros, Long measuredCostMicros, Long estimatedSettledCostMicros, Long pendingEstimateMicros
    ) {
    }

    public record Tokens(long inputTokens, long outputTokens, long cacheCreationInputTokens, long cacheReadInputTokens) {
    }
}
