package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.MemberOrderObservationInternalResponse;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo;
import org.springframework.stereotype.Component;

@Component
public class MemberOrderObservationInternalPresenter {

    public MemberOrderObservationInternalResponse toResponse(MemberOrderObservationInfo info) {
        return new MemberOrderObservationInternalResponse(
            info.observedAt(),
            info.orderStatusCounts().stream()
                .map(count -> new MemberOrderObservationInternalResponse.OrderStatusCount(count.status().name(), count.count()))
                .toList(),
            info.claimStatusCounts().stream()
                .map(count -> new MemberOrderObservationInternalResponse.ClaimStatusCount(count.type().name(), count.status().name(),
                    count.refundFailure() == null ? null : count.refundFailure().name(), count.count()))
                .toList());
    }
}
