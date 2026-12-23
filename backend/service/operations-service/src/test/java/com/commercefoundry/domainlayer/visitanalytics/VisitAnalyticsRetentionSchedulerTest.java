package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class VisitAnalyticsRetentionSchedulerTest {

    private final VisitAnalyticsRetentionSchedulerUseCase useCase = mock(VisitAnalyticsRetentionSchedulerUseCase.class);
    private final LockProvider locks = mock(LockProvider.class);
    private final SimpleLock lock = mock(SimpleLock.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        when(locks.lock(any())).thenReturn(Optional.of(lock));
    }

    @Test
    void countryPurgeIsSkippedWhenFlagIsOff() {
        scheduler(false).purgeExpiredData();

        verify(useCase).purgeExpiredData();
        verify(useCase, never()).purgeExpiredCountryAggregates();
        verify(lock).unlock();
    }

    @Test
    void countryPurgeRunsAfterTheExistingPurgeWhenFlagIsOn() {
        scheduler(true).purgeExpiredData();

        var order = inOrder(useCase, lock);
        order.verify(useCase).purgeExpiredData();
        order.verify(useCase).purgeExpiredCountryAggregates();
        order.verify(lock).unlock();
    }

    @Test
    void countryPurgeFailureIsSwallowedAndLockIsReleased() {
        doThrow(new IllegalStateException("synthetic")).when(useCase).purgeExpiredCountryAggregates();

        assertThatCode(scheduler(true)::purgeExpiredData).doesNotThrowAnyException();

        verify(useCase).purgeExpiredData();
        verify(lock).unlock();
    }

    @Test
    void existingPurgeFailurePropagatesAndSkipsCountryPurge() {
        doThrow(new IllegalStateException("synthetic")).when(useCase).purgeExpiredData();

        assertThatThrownBy(scheduler(true)::purgeExpiredData).isInstanceOf(IllegalStateException.class);

        verify(useCase, never()).purgeExpiredCountryAggregates();
        verify(lock).unlock();
    }

    @Test
    void nothingRunsWhenTheLockIsNotAcquired() {
        when(locks.lock(any())).thenReturn(Optional.empty());

        scheduler(true).purgeExpiredData();

        verifyNoInteractions(useCase);
    }

    /** 수집 ON · 보존 OFF 한 쌍만 거절한다. {@code visit-analytics.enabled} 는 판정에 쓰지 않는다. */
    @ParameterizedTest
    @CsvSource({
        "false, false, false, true", "false, false, true, true", "false, true, false, false", "false, true, true, true",
        "true, false, false, true", "true, false, true, true", "true, true, false, false", "true, true, true, true"
    })
    void startupIsRejectedOnlyWhenCountryCollectionRunsWithoutRetention(boolean enabled, boolean collection, boolean retention, boolean starts) {
        context().withPropertyValues("visit-analytics.enabled=" + enabled, "visit-analytics.country-collection.enabled=" + collection,
            "visit-analytics.country-retention.enabled=" + retention).run(context -> {
                if (starts) {
                    assertThat(context).hasNotFailed().hasSingleBean(VisitAnalyticsRetentionScheduler.class);
                } else {
                    assertThat(context).getFailure().rootCause().isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("visit-analytics.country-collection.enabled")
                        .hasMessageContaining("visit-analytics.country-retention.enabled");
                }
            });
    }

    @Test
    void startupIsAllowedWithoutAnyFlag() {
        context().run(context -> assertThat(context).hasNotFailed().hasSingleBean(VisitAnalyticsRetentionScheduler.class));
    }

    private VisitAnalyticsRetentionScheduler scheduler(boolean countryRetentionEnabled) {
        return new VisitAnalyticsRetentionScheduler(useCase, locks, clock, countryRetentionEnabled, false);
    }

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
            .withBean(VisitAnalyticsRetentionSchedulerUseCase.class, () -> useCase)
            .withBean(LockProvider.class, () -> locks)
            .withBean(Clock.class, () -> clock)
            .withUserConfiguration(VisitAnalyticsRetentionScheduler.class);
    }
}
