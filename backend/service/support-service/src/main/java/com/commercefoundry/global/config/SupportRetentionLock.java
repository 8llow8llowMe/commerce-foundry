package com.commercefoundry.global.config;

import java.time.Clock;
import java.time.Duration;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.provider.jdbc.JdbcLockProvider;

/** 상담 본문 보존 정리의 단일 실행 락(#470). {@code LockProvider} 빈으로 내보내면 outbox 릴레이의 락 공급자까지 바뀌므로 감싼다. */
public final class SupportRetentionLock {

    static final String NAME = "support-conversation-retention";

    private final JdbcLockProvider provider;
    private final Clock clock;

    SupportRetentionLock(DataSource dataSource, String lockTable, Clock clock) {
        this.provider = new JdbcLockProvider(dataSource, lockTable);
        this.clock = clock;
    }

    /** 락을 얻은 경우에만 작업을 실행하고, 작업이 실패해도 락을 반납한다. */
    public boolean runIfAcquired(Duration lockAtMostFor, Runnable work) {
        var acquired = provider.lock(new LockConfiguration(clock.instant(), NAME, lockAtMostFor, Duration.ZERO));
        if (acquired.isEmpty()) {
            return false;
        }
        SimpleLock lock = acquired.get();
        try {
            work.run();
            return true;
        } finally {
            lock.unlock();
        }
    }
}
