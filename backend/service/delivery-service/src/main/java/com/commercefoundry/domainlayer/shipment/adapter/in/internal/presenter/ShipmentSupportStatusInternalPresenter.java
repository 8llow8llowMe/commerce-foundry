package com.commercefoundry.domainlayer.shipment.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentSupportStatusInternalResponse;
import com.commercefoundry.domainlayer.shipment.domain.model.Shipment;
import org.springframework.stereotype.Component;

@Component
public class ShipmentSupportStatusInternalPresenter {

    public ShipmentSupportStatusInternalResponse toResponse(Shipment shipment) {
        return new ShipmentSupportStatusInternalResponse(shipment.customerVisibleStatus().name());
    }
}
