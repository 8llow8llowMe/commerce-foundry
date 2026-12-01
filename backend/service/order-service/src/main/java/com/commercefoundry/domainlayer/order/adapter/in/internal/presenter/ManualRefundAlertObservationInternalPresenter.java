package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ManualRefundAlertObservationInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ManualRefundAlertObservationInternalResponse.Bucket;
import com.commercefoundry.domainlayer.order.application.info.ManualRefundAlertObservationInfo;
import org.springframework.stereotype.Component;

@Component
public class ManualRefundAlertObservationInternalPresenter {

    public ManualRefundAlertObservationInternalResponse toResponse(ManualRefundAlertObservationInfo info) {
        return new ManualRefundAlertObservationInternalResponse(info.observedAt(), info.scanGeneration(),
            bucket(info.permanentDivergence()), bucket(info.restorationFailed()), bucket(info.orderCleanupFailed()));
    }

    private static Bucket bucket(ManualRefundAlertObservationInfo.Bucket info) {
        return new Bucket(info.count(), info.oldestAt());
    }
}
