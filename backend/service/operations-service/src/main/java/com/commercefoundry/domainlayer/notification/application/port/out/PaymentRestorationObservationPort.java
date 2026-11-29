package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.application.port.out.query.PaymentRestorationObservationQueryResult;

/** order-service 결제 반영 재고 복원 작업 관측 (#808). 실패는 {@code NOTIFICATION_054} 다. */
public interface PaymentRestorationObservationPort {
    PaymentRestorationObservationQueryResult observe();
}
