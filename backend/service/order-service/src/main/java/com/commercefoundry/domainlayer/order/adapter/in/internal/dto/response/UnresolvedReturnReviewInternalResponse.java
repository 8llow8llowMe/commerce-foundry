package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import java.time.Instant;
import java.util.List;

/** 미처리 반품 검토 후보. 고객 정보 · 금액 · 실패 원문은 싣지 않는다 (#224). */
public record UnresolvedReturnReviewInternalResponse(List<Candidate> candidates, boolean truncated) {

    public record Candidate(String claimId, String orderId, String status, Instant requestedAt, Instant approvedAt,
                            int attemptCount, Instant nextAttemptAt) {
    }
}
