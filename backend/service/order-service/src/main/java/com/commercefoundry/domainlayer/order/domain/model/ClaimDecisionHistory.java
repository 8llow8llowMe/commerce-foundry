package com.commercefoundry.domainlayer.order.domain.model;

import java.time.Instant;

public record ClaimDecisionHistory(Kind kind, String reason, Instant decidedAt) {
    public enum Kind {
        REFUND_CONFIRMATION,
        COMPLETION,
        CANCELLATION_REJECTION,
        RETURN_REJECTION
    }
}
