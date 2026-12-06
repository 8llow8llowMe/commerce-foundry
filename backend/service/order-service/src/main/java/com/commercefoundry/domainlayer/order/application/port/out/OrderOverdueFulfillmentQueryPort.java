package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import java.time.Instant;
import java.util.List;

public interface OrderOverdueFulfillmentQueryPort {

    List<CandidateQueryResult> findCandidates(OrderOverdueFulfillmentQuery query, int fetchLimit);

    boolean existsWithoutApprovalEvidence();

    record CandidateQueryResult(long orderId, Instant approvedAt) {
    }
}
