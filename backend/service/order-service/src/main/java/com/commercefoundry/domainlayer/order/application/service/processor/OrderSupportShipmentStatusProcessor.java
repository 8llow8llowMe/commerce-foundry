package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class OrderSupportShipmentStatusProcessor {

    private final OrderRepositoryPort orderRepositoryPort;

    public Optional<OrderStatus> findStatus(long orderId, long memberId) {
        return orderRepositoryPort.findByIdAndMemberId(orderId, memberId).map(Order::status);
    }
}
