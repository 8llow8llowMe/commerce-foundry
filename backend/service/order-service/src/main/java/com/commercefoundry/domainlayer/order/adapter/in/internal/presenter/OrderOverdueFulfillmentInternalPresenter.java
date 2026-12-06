package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderOverdueFulfillmentInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderOverdueFulfillmentInternalResponse.Candidate;
import com.commercefoundry.domainlayer.order.application.info.OrderOverdueFulfillmentInfo;
import org.springframework.stereotype.Component;

@Component
public class OrderOverdueFulfillmentInternalPresenter {

    public OrderOverdueFulfillmentInternalResponse toResponse(OrderOverdueFulfillmentInfo info) {
        var candidates = info.candidates().stream().map(row -> new Candidate(Long.toString(row.orderId()), row.approvedAt())).toList();
        return new OrderOverdueFulfillmentInternalResponse(candidates, info.truncated(), info.missingApprovalEvidence());
    }
}
