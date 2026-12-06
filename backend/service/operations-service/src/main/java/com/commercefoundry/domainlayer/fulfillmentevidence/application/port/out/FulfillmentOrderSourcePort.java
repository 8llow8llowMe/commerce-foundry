package com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import java.time.Instant;
import java.util.List;

public interface FulfillmentOrderSourcePort {

    OrderCandidateQueryResult readCandidates(FulfillmentEvidenceQuery query);

    record OrderCandidateQueryResult(List<OrderCandidate> candidates, boolean truncated, boolean missingApprovalEvidence) {
    }

    record OrderCandidate(String orderId, Instant approvedAt) {
    }
}
