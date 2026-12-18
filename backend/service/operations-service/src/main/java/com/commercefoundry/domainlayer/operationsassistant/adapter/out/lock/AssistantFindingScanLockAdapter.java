package com.commercefoundry.domainlayer.operationsassistant.adapter.out.lock;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingScanLockPort;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.springframework.stereotype.Component;

/**
 * ShedLock {@code operations-assistant-finding-scan}. lease 만료가 직렬화를 보장하지 않으므로 저장 쪽(스캔 행 NOWAIT · 관측 시각 증가)이
 * 겹친 스캔을 다시 걸러낸다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantFindingScanLockAdapter implements AssistantFindingScanLockPort {

    static final String LOCK_NAME = "operations-assistant-finding-scan";

    private final LockProvider locks;
    private final Clock clock;
    private final AssistantFindingProperties properties;

    @Override
    public void runLocked(Runnable action) {
        var lock = locks.lock(new LockConfiguration(clock.instant(), LOCK_NAME, properties.scan().lockAtMost(), Duration.ZERO));
        if (lock.isEmpty()) {
            log.info("assistant_finding_scan_skipped reason=lock_busy");
            return;
        }
        try {
            action.run();
        } finally {
            unlock(lock.get());
        }
    }

    /** 스캔이 이미 끝난 뒤의 해제 실패는 스캔 실패로 올리지 않는다 — lease 는 lock-at-most 뒤 저절로 풀린다. */
    private static void unlock(SimpleLock lock) {
        try {
            lock.unlock();
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_scan_unlock_failed");
        }
    }
}
