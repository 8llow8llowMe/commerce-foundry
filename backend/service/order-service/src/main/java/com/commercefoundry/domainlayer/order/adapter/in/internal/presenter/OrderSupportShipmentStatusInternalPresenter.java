package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderSupportShipmentStatusInternalResponse;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import org.springframework.stereotype.Component;

@Component
public class OrderSupportShipmentStatusInternalPresenter {

    public OrderSupportShipmentStatusInternalResponse toResponse(OrderStatus status) {
        return new OrderSupportShipmentStatusInternalResponse(status.name());
    }
}
