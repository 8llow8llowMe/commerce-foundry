package com.commercefoundry.domainlayer.notification.adapter.in.scheduler;

import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.COLLECTION_ENABLED;
import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.ENABLED;

import com.commercefoundry.domainlayer.notification.application.port.in.OrderOutboxAlertSchedulerUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {ENABLED, COLLECTION_ENABLED})
public class OrderOutboxAlertScheduler {

    private final OrderOutboxAlertSchedulerUseCase useCase;

    @Scheduled(scheduler = "orderOutboxAlertTaskScheduler",
        initialDelayString = "${operations.notifications.order-outbox-alert.initial-delay}",
        fixedDelayString = "${operations.notifications.order-outbox-alert.fixed-delay}")
    public void observe() {
        try {
            useCase.observe();
        } catch (RuntimeException ignored) {
            log.warn("Order outbox collection unavailable; retry on next collection");
        }
    }
}
