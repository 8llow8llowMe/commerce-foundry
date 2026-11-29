package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ClaimRefundRecordingObservationInternalResponse;
import com.commercefoundry.domainlayer.order.application.info.ClaimRefundRecordingObservationInfo;
import org.springframework.stereotype.Component;

@Component
public class ClaimRefundRecordingObservationInternalPresenter {

    public ClaimRefundRecordingObservationInternalResponse toResponse(ClaimRefundRecordingObservationInfo info) {
        return new ClaimRefundRecordingObservationInternalResponse(info.observedAt(), info.threshold(), info.stuckCount(), info.oldestFirstFailedAt());
    }
}
