package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import java.time.Instant;
import java.util.List;

public record OrderOverdueFulfillmentInternalResponse(List<Candidate> candidates, boolean truncated, boolean missingApprovalEvidence) {

    public record Candidate(String orderId, Instant approvedAt) {
    }
}
