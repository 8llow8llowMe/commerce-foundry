package com.commercefoundry.domainlayer.notification.adapter.out.lock;

import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertLockPort;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ManualRefundAlertLockAdapter implements ManualRefundAlertLockPort {
    private final LockProvider locks;
    private final Clock clock;

    @Override
    public void runLocked(Runnable action) {
        var lock = locks.lock(new LockConfiguration(clock.instant(), "operations-manual-refund-alert", Duration.ofMinutes(2), Duration.ZERO));
        if (lock.isPresent()) {
            try {
                action.run();
            } finally {
                lock.get().unlock();
            }
        }
    }
}
