package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.scheduler.VisitAnalyticsRetentionScheduler;
import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitAnalyticsRetentionSchedulerUseCase;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class VisitAnalyticsRetentionSchedulerTest {

    private final VisitAnalyticsRetentionSchedulerUseCase useCase = mock(VisitAnalyticsRetentionSchedulerUseCase.class);
    private final LockProvider locks = mock(LockProvider.class);
    private final SimpleLock lock = mock(SimpleLock.class);
    private VisitAnalyticsRetentionScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new VisitAnalyticsRetentionScheduler(useCase, locks, Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), ZoneOffset.UTC));
        when(locks.lock(any())).thenReturn(Optional.of(lock));
    }

    @Test
    void countryPurgeIsSkippedWhenFlagIsOff() {
        scheduler.purgeExpiredData();

        verify(useCase).purgeExpiredData();
        verify(useCase, never()).purgeExpiredCountryAggregates();
        verify(lock).unlock();
    }

    @Test
    void countryPurgeRunsAfterTheExistingPurgeWhenFlagIsOn() {
        ReflectionTestUtils.setField(scheduler, "countryRetentionEnabled", true);

        scheduler.purgeExpiredData();

        var order = inOrder(useCase, lock);
        order.verify(useCase).purgeExpiredData();
        order.verify(useCase).purgeExpiredCountryAggregates();
        order.verify(lock).unlock();
    }

    @Test
    void countryPurgeFailureIsSwallowedAndLockIsReleased() {
        ReflectionTestUtils.setField(scheduler, "countryRetentionEnabled", true);
        doThrow(new IllegalStateException("synthetic")).when(useCase).purgeExpiredCountryAggregates();

        assertThatCode(scheduler::purgeExpiredData).doesNotThrowAnyException();

        verify(useCase).purgeExpiredData();
        verify(lock).unlock();
    }

    @Test
    void existingPurgeFailurePropagatesAndSkipsCountryPurge() {
        ReflectionTestUtils.setField(scheduler, "countryRetentionEnabled", true);
        doThrow(new IllegalStateException("synthetic")).when(useCase).purgeExpiredData();

        assertThatThrownBy(scheduler::purgeExpiredData).isInstanceOf(IllegalStateException.class);

        verify(useCase, never()).purgeExpiredCountryAggregates();
        verify(lock).unlock();
    }

    @Test
    void nothingRunsWhenTheLockIsNotAcquired() {
        ReflectionTestUtils.setField(scheduler, "countryRetentionEnabled", true);
        when(locks.lock(any())).thenReturn(Optional.empty());

        scheduler.purgeExpiredData();

        verifyNoInteractions(useCase);
    }
}
