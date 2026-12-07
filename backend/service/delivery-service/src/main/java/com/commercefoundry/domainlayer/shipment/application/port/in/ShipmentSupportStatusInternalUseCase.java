package com.commercefoundry.domainlayer.shipment.application.port.in;

import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentSupportStatusInternalResponse;

public interface ShipmentSupportStatusInternalUseCase {

    ShipmentSupportStatusInternalResponse getSupportStatus(long orderId, long memberId);
}
