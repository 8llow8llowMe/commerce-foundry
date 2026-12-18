package com.commercefoundry.domainlayer.notification.adapter.out.lock;

import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffReminderLockPort;
import com.commercefoundry.global.properties.CsHandoffAlertProperties;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.springframework.stereotype.Component;

/**
 * ShedLock {@code operations-cs-handoff-reminder}. lease 만료로 두 주기가 겹쳐도 대화별 억제 판정(조건부 UPDATE)이 한 번만 알리게 한다 —
 * 락은 중복 원격 조회를 줄이는 용도다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CsHandoffReminderLockAdapter implements CsHandoffReminderLockPort {
    static final String LOCK_NAME = "operations-cs-handoff-reminder";
    private final LockProvider locks;
    private final Clock clock;
    private final CsHandoffAlertProperties properties;

    @Override
    public void runLocked(Runnable action) {
        var lock = locks.lock(new LockConfiguration(clock.instant(), LOCK_NAME, properties.reminder().lockAtMost(), Duration.ZERO));
        if (lock.isEmpty()) {
            log.info("cs_handoff_reminder_skipped reason=lock_busy");
            return;
        }
        try {
            action.run();
        } finally {
            unlock(lock.get());
        }
    }

    /** 주기가 이미 끝난 뒤의 해제 실패는 주기 실패로 올리지 않는다 — lease 는 lock-at-most 뒤 저절로 풀린다. */
    private static void unlock(SimpleLock lock) {
        try {
            lock.unlock();
        } catch (RuntimeException ignored) {
            log.warn("cs_handoff_reminder_unlock_failed");
        }
    }
}
