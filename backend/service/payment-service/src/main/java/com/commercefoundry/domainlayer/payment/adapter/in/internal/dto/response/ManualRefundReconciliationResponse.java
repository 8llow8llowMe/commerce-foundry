package com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response;

import java.util.List;

public record ManualRefundReconciliationResponse(String upperClaimId, List<Candidate> items, String nextAfterClaimId) {

    public record Candidate(String claimId, String paymentId, String status) {
    }
}
