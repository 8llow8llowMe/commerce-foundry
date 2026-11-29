package com.commercefoundry.domainlayer.notification.adapter.out.lock;

import com.commercefoundry.domainlayer.notification.application.port.out.PaymentRestorationAlertLockPort;
import com.commercefoundry.global.properties.PaymentRestorationAlertProperties;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentRestorationAlertLockAdapter implements PaymentRestorationAlertLockPort {
    static final String LOCK_NAME = "operations-payment-restoration-alert";
    private final LockProvider locks;
    private final Clock clock;
    private final PaymentRestorationAlertProperties properties;

    @Override
    public void runLocked(Runnable action) {
        var lock = locks.lock(new LockConfiguration(clock.instant(), LOCK_NAME, properties.lockAtMost(), Duration.ZERO));
        if (lock.isPresent()) {
            try {
                action.run();
            } finally {
                lock.get().unlock();
            }
        }
    }
}
