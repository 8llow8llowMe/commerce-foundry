package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.application.port.out.query.OutboxObservationQueryResult;

public interface PaymentOutboxObservationPort {
    OutboxObservationQueryResult observe();
}
