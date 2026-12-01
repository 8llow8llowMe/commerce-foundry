package com.commercefoundry.domainlayer.notification.adapter.out.client;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.ManualRefundAlertObservationClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.ManualRefundAlertObservationInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertObservationPort;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ManualRefundAlertObservationAdapter implements ManualRefundAlertObservationPort {

    private final ManualRefundAlertObservationClient client;
    private final ManualRefundAlertObservationInternalResponseSupport support;
    private final CircuitBreakerRegistry registry;

    @Override
    public ManualRefundAlertObservation observe() {
        try {
            return registry.circuitBreaker("order-manual-refund-alert-observation").executeSupplier(() -> support.parse(client.observation()));
        } catch (RuntimeException ignored) {
            throw new NotificationException(NotificationErrorCode.REFUND_RECORDING_OBSERVATION_UNAVAILABLE);
        }
    }
}
