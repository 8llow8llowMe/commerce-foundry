package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.UnresolvedReturnReviewInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.UnresolvedReturnReviewInternalResponse.Candidate;
import com.commercefoundry.domainlayer.order.application.info.UnresolvedReturnReviewInfo;
import org.springframework.stereotype.Component;

@Component
public class UnresolvedReturnReviewInternalPresenter {

    public UnresolvedReturnReviewInternalResponse toResponse(UnresolvedReturnReviewInfo info) {
        var candidates = info.candidates().stream()
            .map(row -> new Candidate(Long.toString(row.claimId()), Long.toString(row.orderId()), row.status().name(),
                row.requestedAt(), row.approvedAt(), row.attemptCount(), row.nextAttemptAt()))
            .toList();
        return new UnresolvedReturnReviewInternalResponse(candidates, info.truncated());
    }
}
