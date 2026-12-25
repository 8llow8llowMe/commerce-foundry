package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.HighValueOrderReviewInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.HighValueOrderReviewInternalResponse.Candidate;
import com.commercefoundry.domainlayer.order.application.info.HighValueOrderReviewInfo;
import org.springframework.stereotype.Component;

@Component
public class HighValueOrderReviewInternalPresenter {

    public HighValueOrderReviewInternalResponse toResponse(HighValueOrderReviewInfo info) {
        var candidates = info.candidates().stream()
            .map(row -> new Candidate(Long.toString(row.orderId()), row.orderedAt()))
            .toList();
        return new HighValueOrderReviewInternalResponse(candidates, info.truncated());
    }
}
