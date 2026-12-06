package com.commercefoundry.domainlayer.shipment.application.info;

import java.time.Instant;

/** 배송 서비스에 저장된 송장 근거. 출고 시각은 송장에 기록한 시각이며 주문 반영 확인과 구분한다. */
public record ShipmentObservationInfo(long orderId, Instant shippedAt, boolean orderSynced) {
}
