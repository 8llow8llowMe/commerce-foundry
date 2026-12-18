package com.commercefoundry.domainlayer.operationsassistant.adapter.out.lock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 운영 비서 탐지 스캔 ShedLock (#224 P1-3) — 락을 못 잡으면 실행하지 않고, 해제 실패는 삼키며, 실행 실패는 해제한 뒤 그대로 올린다. */
@ExtendWith(OutputCaptureExtension.class)
class AssistantFindingScanLockAdapterTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");

    private final LockProvider locks = mock(LockProvider.class);
    private final SimpleLock lock = mock(SimpleLock.class);
    private final AtomicInteger runs = new AtomicInteger();
    private final AssistantFindingScanLockAdapter adapter = new AssistantFindingScanLockAdapter(locks, Clock.fixed(NOW, ZoneOffset.UTC),
        new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, Duration.ofMinutes(7)), null));

    @Test
    void aHeldLockSkipsTheScanWithoutRunningIt(CapturedOutput output) {
        when(locks.lock(any())).thenReturn(Optional.empty());

        adapter.runLocked(runs::incrementAndGet);

        assertThat(runs).hasValue(0);
        assertThat(output.getAll()).contains("assistant_finding_scan_skipped reason=lock_busy");
    }

    @Test
    void anAcquiredLockRunsOnceWithTheConfiguredLeaseAndIsReleased() {
        when(locks.lock(any())).thenReturn(Optional.of(lock));

        adapter.runLocked(runs::incrementAndGet);

        assertThat(runs).hasValue(1);
        var configuration = ArgumentCaptor.forClass(LockConfiguration.class);
        verify(locks).lock(configuration.capture());
        assertThat(configuration.getValue().getName()).isEqualTo(AssistantFindingScanLockAdapter.LOCK_NAME);
        assertThat(configuration.getValue().getLockAtMostUntil()).isEqualTo(NOW.plus(Duration.ofMinutes(7)));
        assertThat(configuration.getValue().getLockAtLeastUntil()).as("lockAtLeast 0 — 끝나면 바로 풀어 다른 인스턴스가 잡을 수 있다").isEqualTo(NOW);
        verify(lock).unlock();
    }

    @Test
    void aReleaseFailureAfterTheScanIsSwallowedWithAFixedLine(CapturedOutput output) {
        when(locks.lock(any())).thenReturn(Optional.of(lock));
        doThrow(new IllegalStateException("synthetic unlock")).when(lock).unlock();

        assertThatCode(() -> adapter.runLocked(runs::incrementAndGet)).doesNotThrowAnyException();

        assertThat(runs).hasValue(1);
        assertThat(output.getAll()).contains("assistant_finding_scan_unlock_failed").doesNotContain("synthetic unlock").doesNotContain("IllegalStateException");
    }

    @Test
    void aFailingScanStillReleasesTheLockAndPropagates() {
        when(locks.lock(any())).thenReturn(Optional.of(lock));

        assertThatThrownBy(() -> adapter.runLocked(() -> {
            throw new IllegalStateException("synthetic scan");
        })).isInstanceOf(IllegalStateException.class);

        verify(lock).unlock();
    }
}
