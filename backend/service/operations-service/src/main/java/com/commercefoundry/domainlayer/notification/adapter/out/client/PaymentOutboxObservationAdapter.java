package com.commercefoundry.domainlayer.notification.adapter.out.client;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.PaymentOutboxObservationClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.OutboxObservationInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentOutboxObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.query.OutboxObservationQueryResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentOutboxObservationAdapter implements PaymentOutboxObservationPort {
    private final PaymentOutboxObservationClient client;
    private final OutboxObservationInternalResponseSupport support;
    @Override
    public OutboxObservationQueryResult observe() {
        return support.observe("payment-service", NotificationErrorCode.OUTBOX_OBSERVATION_UNAVAILABLE, client::ready);
    }
}
