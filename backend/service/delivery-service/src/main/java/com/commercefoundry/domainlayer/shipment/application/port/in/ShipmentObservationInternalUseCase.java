package com.commercefoundry.domainlayer.shipment.application.port.in;

import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentObservationInternalResponse;
import java.util.List;

public interface ShipmentObservationInternalUseCase {

    int MAX_IDS = 100;

    ShipmentObservationInternalResponse observe(List<Long> ids);
}
