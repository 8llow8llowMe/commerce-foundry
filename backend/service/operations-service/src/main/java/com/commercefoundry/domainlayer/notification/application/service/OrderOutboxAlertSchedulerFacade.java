package com.commercefoundry.domainlayer.notification.application.service;

import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.COLLECTION_ENABLED;
import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.ENABLED;

import com.commercefoundry.domainlayer.notification.application.port.in.OrderOutboxAlertSchedulerUseCase;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxAlertPushPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.OrderOutboxAlertSourceProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OrderOutboxAlertStateProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {ENABLED, COLLECTION_ENABLED})
public class OrderOutboxAlertSchedulerFacade implements OrderOutboxAlertSchedulerUseCase {

    private final OrderOutboxAlertSourceProcessor observations;
    private final OrderOutboxAlertStateProcessor state;
    private final OrderOutboxAlertPushPort push;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void observe() {
        observations.runLocked(() -> {
            var recipients = observations.recipients();
            var committed = state.accept(observations.read(), recipients);
            // The separate transaction proxy returns only after successful commit.
            if (!committed.isEmpty()) {
                push.enqueue(committed);
            }
        });
    }
}
