package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportOwnedOrderClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportOwnedShipmentClient;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "support.shipment-answer", name = "enabled", havingValue = "true")
public class OwnedShipmentClientAdapter implements OwnedShipmentQueryPort {
    private final SupportOwnedOrderClient orders;
    private final SupportOwnedShipmentClient shipments;

    @Override
    public Optional<OrderStage> findOrder(long orderId, long memberId) {
        return body(orders.find(orderId, memberId)).map(response -> switch (status(response.status())) {
            case "PAID", "MAKING", "PREPARING" -> OrderStage.BEFORE_SHIPMENT;
            case "SHIPPING" -> OrderStage.SHIPPING;
            case "DELIVERED", "PURCHASE_CONFIRMED" -> OrderStage.DELIVERED;
            case "PENDING_PAYMENT", "EXPIRED", "CANCEL_REQUESTED", "CANCELED", "RETURN_REQUESTED", "RETURNED" -> OrderStage.UNAVAILABLE;
            default -> throw invalidStatus();
        });
    }

    @Override
    public Optional<ShipmentState> findShipment(long orderId, long memberId) {
        return body(shipments.find(orderId, memberId)).map(response -> switch (status(response.status())) {
            case "SHIPPED" -> ShipmentState.SHIPPED;
            case "IN_TRANSIT" -> ShipmentState.IN_TRANSIT;
            case "DELIVERED" -> ShipmentState.DELIVERED;
            default -> throw invalidStatus();
        });
    }

    private static <T> Optional<T> body(Response<T> response) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success()) {
            throw new IllegalStateException("Invalid owned shipment lookup response");
        }
        return Optional.ofNullable(response.dataBody());
    }

    private static String status(String value) {
        if (value == null) {
            throw invalidStatus();
        }
        return value;
    }

    private static IllegalStateException invalidStatus() {
        return new IllegalStateException("Invalid owned shipment status");
    }
}
