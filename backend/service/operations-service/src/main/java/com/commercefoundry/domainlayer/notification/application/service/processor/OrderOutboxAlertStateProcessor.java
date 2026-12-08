package com.commercefoundry.domainlayer.notification.application.service.processor;

import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.COLLECTION_ENABLED;
import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.ENABLED;

import com.commercefoundry.domainlayer.notification.application.info.OrderOutboxAlertSample;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OutboxAlertStatePort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState.Signal;
import com.commercefoundry.global.properties.OrderOutboxAlertProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Component
@ConditionalOnBooleanProperty(name = {ENABLED, COLLECTION_ENABLED})
public class OrderOutboxAlertStateProcessor {

    static final String SOURCE_TYPE = "ORDER_OUTBOX_ALERT";
    private final OutboxAlertStatePort states;
    private final NotificationRepositoryPort notifications;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;
    private final OrderOutboxAlertProperties properties;
    private final LongSupplier ticker;

    public OrderOutboxAlertStateProcessor(OutboxAlertStatePort states, NotificationRepositoryPort notifications, SnowflakeIdGenerator ids,
                                          Clock clock, OrderOutboxAlertProperties properties,
                                          @Qualifier("orderOutboxAlertTicker") LongSupplier ticker) {
        this.states = states;
        this.notifications = notifications;
        this.ids = ids;
        this.clock = clock;
        this.properties = properties;
        this.ticker = ticker;
    }

    @Transactional(timeout = 15)
    public List<Notification> accept(OrderOutboxAlertSample sample, List<Long> recipients) {
        var previous = states.findLocked(OutboxAlertStatePort.ORDER).orElse(null);
        var now = clock.instant();
        long elapsed = ticker.getAsLong() - sample.startedNanos();
        if (sample.afterHttp().isBefore(sample.beforeHttp()) || now.isBefore(sample.afterHttp())
            || elapsed < 0 || elapsed > properties.maxObservationAge().toNanos()) {
            log.warn("Order outbox observation rejected: local timing invalid");
            return List.of();
        }
        var decision = OutboxAlertState.accept(previous, sample.observedAt(), sample.readyUnpublishedCount(), sample.oldestReadyAvailableAt(),
            now, properties.threshold(), properties.suppression(), properties.maxObservationAge());
        if (decision.state() == previous) {
            log.warn("Order outbox observation rejected: freshness or watermark invalid");
            return List.of();
        }
        states.save(OutboxAlertStatePort.ORDER, decision.state(), previous == null);
        if (decision.signal() == Signal.NONE) {
            return List.of();
        }
        return saveNotifications(decision.signal(), recipients);
    }

    private List<Notification> saveNotifications(Signal signal, List<Long> recipients) {
        boolean stalled = signal == Signal.STALLED;
        var severity = stalled ? properties.stalledSeverity() : NotificationSeverity.INFO;
        String title = stalled ? "주문 서비스의 이벤트 발행이 지연되고 있습니다." : "주문 서비스의 발행 가능한 대기 이벤트가 해소되었습니다.";
        var saved = new ArrayList<Notification>(recipients.size());
        for (long recipient : recipients) {
            long id = ids.generateId();
            saved.add(notifications.insert(Notification.create(id, new NotificationRequest(NotificationKind.ANOMALY,
                severity, title, null, recipient, SOURCE_TYPE, id))));
        }
        return List.copyOf(saved);
    }
}
