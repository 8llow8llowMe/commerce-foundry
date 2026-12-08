package com.commercefoundry.domainlayer.notification.adapter.out.stream;

import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.COLLECTION_ENABLED;
import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.ENABLED;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxAlertPushPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.util.List;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@ConditionalOnBooleanProperty(name = {ENABLED, COLLECTION_ENABLED})
public class OrderOutboxAlertPushAdapter implements OrderOutboxAlertPushPort {

    private final NotificationPushPort push;
    private final Executor executor;

    public OrderOutboxAlertPushAdapter(NotificationPushPort push, @Qualifier("orderOutboxAlertPushExecutor") Executor executor) {
        this.push = push;
        this.executor = executor;
    }

    @Override
    public void enqueue(List<Notification> committed) {
        try {
            var batch = List.copyOf(committed);
            executor.execute(() -> deliver(batch));
        } catch (RuntimeException ignored) {
            log.warn("Order outbox notification queue unavailable; persisted notification remains available");
        }
    }

    private void deliver(List<Notification> batch) {
        for (var notification : batch) {
            try {
                push.push(notification);
            } catch (RuntimeException ignored) {
                log.warn("Order outbox notification push unavailable; persisted notification remains available");
            }
        }
    }
}
