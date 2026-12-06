package com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public interface FulfillmentShipmentSourcePort {

    Map<String, ShipmentQueryResult> readShipments(List<String> orderIds);

    record ShipmentQueryResult(Instant shippedAt, boolean orderSynced) {
    }
}
