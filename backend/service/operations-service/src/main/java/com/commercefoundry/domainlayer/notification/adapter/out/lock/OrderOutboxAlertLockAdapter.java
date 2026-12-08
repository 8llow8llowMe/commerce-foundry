package com.commercefoundry.domainlayer.notification.adapter.out.lock;

import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.COLLECTION_ENABLED;
import static com.commercefoundry.global.properties.OrderOutboxAlertProperties.ENABLED;

import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxAlertLockPort;
import com.commercefoundry.global.properties.OrderOutboxAlertProperties;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {ENABLED, COLLECTION_ENABLED})
public class OrderOutboxAlertLockAdapter implements OrderOutboxAlertLockPort {

    private final LockProvider locks;
    private final Clock clock;
    private final OrderOutboxAlertProperties properties;

    @Override
    public void runLocked(Runnable collect) {
        var lock = locks.lock(new LockConfiguration(clock.instant(), "operations-order-outbox-alert", properties.lockAtMost(), Duration.ZERO));
        if (lock.isPresent()) {
            try {
                collect.run();
            } finally {
                lock.get().unlock();
            }
        }
    }
}
