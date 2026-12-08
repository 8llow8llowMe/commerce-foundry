package com.commercefoundry.domainlayer.notification.application.service;

import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.COLLECTION_ENABLED;
import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.ENABLED;

import com.commercefoundry.domainlayer.notification.application.port.in.OrderOutboxAlertSchedulerUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.OrderOutboxAlertIoProcessor;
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

    private final OrderOutboxAlertIoProcessor io;
    private final OrderOutboxAlertStateProcessor state;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void observe() {
        io.runLocked(() -> {
            var recipients = io.recipients();
            var committed = state.accept(io.read(), recipients);
            // The separate transaction proxy returns only after successful commit.
            io.enqueue(committed);
        });
    }
}
