package com.commercefoundry.domainlayer.notification.adapter.out.client;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.OrderOutboxObservationClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.OutboxObservationInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.query.OutboxObservationQueryResult;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty("operations.notifications.order-outbox-alert.enabled")
public class OrderOutboxObservationAdapter implements OrderOutboxObservationPort {

    private final OrderOutboxObservationClient client;
    private final OutboxObservationInternalResponseSupport support;

    @Override
    public OutboxObservationQueryResult observe() {
        return support.observe("order-outbox-observation", NotificationErrorCode.ORDER_OUTBOX_OBSERVATION_UNAVAILABLE, () -> {
            var response = client.ready();
            if (!HttpStatus.OK.equals(response.getStatusCode())) {
                throw new IllegalArgumentException("Invalid order observation status");
            }
            var envelope = response.getBody();
            if (envelope == null || !envelope.path("dataBody").isObject() || envelope.path("dataBody").size() != 3) {
                throw new IllegalArgumentException("Invalid order observation body");
            }
            return envelope;
        });
    }
}
