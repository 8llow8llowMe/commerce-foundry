package com.commercefoundry.domainlayer.conversation.application.port.out;

import java.util.Optional;

/** 상담 소유 회원과 주문을 함께 대조한 읽기 결과. 주문·회원 식별자나 고객 정보는 반환하지 않는다. */
public interface OwnedShipmentQueryPort {

    Optional<OrderStage> findOrder(long orderId, long memberId);

    Optional<ShipmentState> findShipment(long orderId, long memberId);

    enum OrderStage {
        BEFORE_SHIPMENT, SHIPPING, DELIVERED, UNAVAILABLE
    }

    enum ShipmentState {
        SHIPPED, IN_TRANSIT, DELIVERED
    }
}
