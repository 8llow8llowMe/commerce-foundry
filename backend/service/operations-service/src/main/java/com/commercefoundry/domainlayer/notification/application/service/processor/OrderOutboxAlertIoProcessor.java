package com.commercefoundry.domainlayer.notification.application.service.processor;

import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.COLLECTION_ENABLED;
import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.ENABLED;

import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.info.OrderOutboxAlertSample;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxAlertRecipientPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxAlertLockPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxAlertPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxObservationPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty(name = {ENABLED, COLLECTION_ENABLED})
public class OrderOutboxAlertIoProcessor {

    private final OrderOutboxAlertRecipientPort recipients;
    private final OrderOutboxObservationPort source;
    private final OrderOutboxAlertLockPort lock;
    private final OrderOutboxAlertPushPort push;
    private final Clock clock;
    private final LongSupplier ticker;

    public OrderOutboxAlertIoProcessor(OrderOutboxAlertRecipientPort recipients, OrderOutboxObservationPort source, OrderOutboxAlertLockPort lock,
                                       OrderOutboxAlertPushPort push, Clock clock, @Qualifier("orderOutboxAlertTicker") LongSupplier ticker) {
        this.recipients = recipients;
        this.source = source;
        this.lock = lock;
        this.push = push;
        this.clock = clock;
        this.ticker = ticker;
    }

    public void runLocked(Runnable collect) {
        lock.runLocked(collect);
    }

    public List<Long> recipients() {
        var ids = recipients.findOrderOutboxRecipients();
        if (ids.isEmpty() || ids.size() > 1000 || ids.stream().anyMatch(id -> id == null || id <= 0)
            || new HashSet<>(ids).size() != ids.size()) {
            throw new NotificationException(NotificationErrorCode.RECIPIENTS_UNAVAILABLE);
        }
        return List.copyOf(ids);
    }

    public void enqueue(List<Notification> committed) {
        if (!committed.isEmpty()) {
            push.enqueue(committed);
        }
    }

    public OrderOutboxAlertSample read() {
        var before = clock.instant();
        long started = ticker.getAsLong();
        var observation = source.observe();
        var after = clock.instant();
        return new OrderOutboxAlertSample(observation.observedAt(), observation.readyUnpublishedCount(),
            observation.oldestReadyAvailableAt(), before, after, started);
    }
}
