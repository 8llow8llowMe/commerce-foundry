package com.commercefoundry.domainlayer.shipment.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentObservationInternalResponse;
import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentObservationInternalResponse.Item;
import com.commercefoundry.domainlayer.shipment.application.info.ShipmentObservationInfo;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ShipmentObservationInternalPresenter {

    public ShipmentObservationInternalResponse toResponse(List<ShipmentObservationInfo> observations) {
        return new ShipmentObservationInternalResponse(observations.stream()
            .map(observation -> new Item(Long.toString(observation.orderId()), observation.shippedAt(), observation.orderSynced()))
            .toList());
    }
}
