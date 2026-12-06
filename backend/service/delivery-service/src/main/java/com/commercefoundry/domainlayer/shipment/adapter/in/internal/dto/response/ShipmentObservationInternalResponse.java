package com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response;

import java.time.Instant;
import java.util.List;

public record ShipmentObservationInternalResponse(List<Item> items) {

    public record Item(String orderId, Instant shippedAt, boolean orderSynced) {
    }
}
