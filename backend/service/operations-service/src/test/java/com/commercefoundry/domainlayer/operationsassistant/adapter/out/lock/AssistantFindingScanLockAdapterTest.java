package com.commercefoundry.domainlayer.operationsassistant.adapter.out.lock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * 운영 비서 탐지 스캔 ShedLock (#224 P1-3 · P2) — 종류마다 다른 이름(미출고는 P1-3 이름 그대로)으로 잡고, 락을 못 잡으면 실행하지 않으며,
 * 해제 실패는 삼키고, 실행 실패는 해제한 뒤 그대로 올린다.
 */
@ExtendWith(OutputCaptureExtension.class)
class AssistantFindingScanLockAdapterTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");

    private final LockProvider locks = mock(LockProvider.class);
    private final SimpleLock lock = mock(SimpleLock.class);
    private final AtomicInteger runs = new AtomicInteger();
    private final AssistantFindingScanLockAdapter adapter = new AssistantFindingScanLockAdapter(locks, Clock.fixed(NOW, ZoneOffset.UTC),
        new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, Duration.ofMinutes(7)), null, null, null, null, null, null, null));

    @Test
    void eachTypeHasItsOwnLockNameAndTheOverdueNameIsUnchanged() {
        assertThat(AssistantFindingScanLockAdapter.lockName(AssistantFindingType.OVERDUE_FULFILLMENT)).isEqualTo("operations-assistant-finding-scan");
        assertThat(AssistantFindingScanLockAdapter.lockName(AssistantFindingType.UNRESOLVED_RETURN))
            .isEqualTo("operations-assistant-finding-scan-unresolved-return");
        assertThat(AssistantFindingScanLockAdapter.lockName(AssistantFindingType.PAYMENT_UNKNOWN_STUCK))
            .isEqualTo("operations-assistant-finding-scan-payment-unknown-stuck");
        assertThat(AssistantFindingScanLockAdapter.lockName(AssistantFindingType.REPEATED_CANCELLATION))
            .isEqualTo("operations-assistant-finding-scan-repeated-cancellation");
        assertThat(AssistantFindingScanLockAdapter.lockName(AssistantFindingType.HIGH_VALUE_ORDER))
            .isEqualTo("operations-assistant-finding-scan-high-value-order");
        assertThat(AssistantFindingScanLockAdapter.lockName(AssistantFindingType.SHARED_SHIPPING_ADDRESS))
            .isEqualTo("operations-assistant-finding-scan-shared-shipping-address");
        assertThat(AssistantFindingScanLockAdapter.lockName(AssistantFindingType.PAYMENT_FAILURE_SPIKE))
            .isEqualTo("operations-assistant-finding-scan-payment-failure-spike");
        var names = Arrays.stream(AssistantFindingType.values()).map(AssistantFindingScanLockAdapter::lockName).toList();
        // shedlock.name 은 varchar(64) 다.
        assertThat(names).doesNotHaveDuplicates().allSatisfy(name -> assertThat(name.length()).isLessThanOrEqualTo(64));
    }

    @ParameterizedTest
    @EnumSource(AssistantFindingType.class)
    void aHeldLockSkipsTheScanWithoutRunningIt(AssistantFindingType type, CapturedOutput output) {
        when(locks.lock(any())).thenReturn(Optional.empty());

        adapter.runLocked(type, runs::incrementAndGet);

        assertThat(runs).hasValue(0);
        assertThat(output.getAll()).contains("assistant_finding_scan_skipped type=" + type + " reason=lock_busy");
    }

    @ParameterizedTest
    @EnumSource(AssistantFindingType.class)
    void anAcquiredLockRunsOnceUnderTheTypeNameWithTheConfiguredLeaseAndIsReleased(AssistantFindingType type) {
        when(locks.lock(any())).thenReturn(Optional.of(lock));

        adapter.runLocked(type, runs::incrementAndGet);

        assertThat(runs).hasValue(1);
        var configuration = ArgumentCaptor.forClass(LockConfiguration.class);
        verify(locks).lock(configuration.capture());
        assertThat(configuration.getValue().getName()).isEqualTo(AssistantFindingScanLockAdapter.lockName(type));
        assertThat(configuration.getValue().getLockAtMostUntil()).isEqualTo(NOW.plus(Duration.ofMinutes(7)));
        assertThat(configuration.getValue().getLockAtLeastUntil()).as("lockAtLeast 0 — 끝나면 바로 풀어 다른 인스턴스가 잡을 수 있다").isEqualTo(NOW);
        verify(lock).unlock();
    }

    @Test
    void aReleaseFailureAfterTheScanIsSwallowedWithAFixedLine(CapturedOutput output) {
        when(locks.lock(any())).thenReturn(Optional.of(lock));
        doThrow(new IllegalStateException("synthetic unlock")).when(lock).unlock();

        assertThatCode(() -> adapter.runLocked(AssistantFindingType.UNRESOLVED_RETURN, runs::incrementAndGet)).doesNotThrowAnyException();

        assertThat(runs).hasValue(1);
        assertThat(output.getAll()).contains("assistant_finding_scan_unlock_failed").doesNotContain("synthetic unlock").doesNotContain("IllegalStateException");
    }

    @Test
    void aFailingScanStillReleasesTheLockAndPropagates() {
        when(locks.lock(any())).thenReturn(Optional.of(lock));

        assertThatThrownBy(() -> adapter.runLocked(AssistantFindingType.OVERDUE_FULFILLMENT, () -> {
            throw new IllegalStateException("synthetic scan");
        })).isInstanceOf(IllegalStateException.class);

        verify(lock).unlock();
    }
}
