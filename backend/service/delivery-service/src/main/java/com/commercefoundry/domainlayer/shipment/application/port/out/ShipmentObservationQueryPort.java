package com.commercefoundry.domainlayer.shipment.application.port.out;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface ShipmentObservationQueryPort {

    List<ShipmentObservationQueryResult> findByOrderIds(Collection<Long> orderIds);

    record ShipmentObservationQueryResult(long orderId, Instant shippedAt, boolean orderSynced) {
    }
}
