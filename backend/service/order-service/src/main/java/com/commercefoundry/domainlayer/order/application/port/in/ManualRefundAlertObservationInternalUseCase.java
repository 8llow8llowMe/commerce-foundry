package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ManualRefundAlertObservationInternalResponse;

public interface ManualRefundAlertObservationInternalUseCase {

    ManualRefundAlertObservationInternalResponse observe();
}
