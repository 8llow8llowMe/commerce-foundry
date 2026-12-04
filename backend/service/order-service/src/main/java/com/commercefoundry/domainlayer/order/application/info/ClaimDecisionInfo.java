package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import java.time.Instant;

public record ClaimDecisionInfo(Kind kind, String reason, Instant decidedAt) {
    public static ClaimDecisionInfo from(ClaimDecisionHistory history) {
        return new ClaimDecisionInfo(history.kind(), history.reason(), history.decidedAt());
    }
}
