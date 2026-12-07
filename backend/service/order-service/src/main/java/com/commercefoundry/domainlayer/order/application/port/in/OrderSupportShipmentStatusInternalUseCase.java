package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderSupportShipmentStatusInternalResponse;

public interface OrderSupportShipmentStatusInternalUseCase {

    /** 주문이 없거나 회원 소유가 아니면 null을 반환한다. */
    OrderSupportShipmentStatusInternalResponse getStatus(long orderId, long memberId);
}
