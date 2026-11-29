package com.commercefoundry.domainlayer.notification.adapter.out.lock;

import com.commercefoundry.domainlayer.notification.application.port.out.RefundRecordingAlertLockPort;
import com.commercefoundry.global.properties.RefundRecordingAlertProperties;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RefundRecordingAlertLockAdapter implements RefundRecordingAlertLockPort {

    static final String LOCK_NAME = "operations-refund-recording-alert";

    private final LockProvider locks;
    private final Clock clock;
    private final RefundRecordingAlertProperties properties;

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
