package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation;

/** order-service 수동 환불 대사 관측 (#910 C1). 원천 실패는 0건 관측으로 대체하지 않는다. */
public interface ManualRefundAlertObservationPort {

    ManualRefundAlertObservation observe();
}
