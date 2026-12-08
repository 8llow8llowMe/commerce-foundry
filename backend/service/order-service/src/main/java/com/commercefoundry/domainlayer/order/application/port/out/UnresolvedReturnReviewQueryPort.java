package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.command.UnresolvedReturnReviewQuery;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import java.time.Instant;
import java.util.List;

public interface UnresolvedReturnReviewQueryPort {

    List<CandidateQueryResult> findCandidates(UnresolvedReturnReviewQuery query, int fetchLimit);

    record CandidateQueryResult(
        long claimId, long orderId, Claim.Status status, Instant requestedAt, Instant approvedAt, int attemptCount, Instant nextAttemptAt
    ) {
    }
}
