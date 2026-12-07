package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record ConversationAiUsage(Status status, List<Group> groups, Instant capturedAt) {

    public enum Status {
        NOT_AGGREGATED, UNAVAILABLE, UNOBSERVED, OBSERVED
    }

    public record Observation(Instant capturedAt, List<Group> groups) {
        public Observation {
            Objects.requireNonNull(capturedAt);
            groups = List.copyOf(groups);
        }
    }

    public record Group(
        String feature, String provider, String model, String costCurrency, Tokens measuredTokens,
        Long settledCostMicros, Long measuredCostMicros, Long estimatedSettledCostMicros, Long pendingEstimateMicros
    ) {
    }

    public record Tokens(long inputTokens, long outputTokens, long cacheCreationInputTokens, long cacheReadInputTokens) {
    }
}
