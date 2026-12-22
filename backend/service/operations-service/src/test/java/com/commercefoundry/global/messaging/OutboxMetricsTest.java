package com.commercefoundry.global.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.internal.DefaultGauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class OutboxMetricsTest {

    private static final Instant NOW = Instant.parse("2026-11-02T03:00:00Z");
    private static final String COUNT = "commerce.messaging.outbox.unpublished.count";
    private static final String COUNT_FAILURES = "commerce.messaging.outbox.unpublished.count.observation.failed.total";
    private static final String AGE = "commerce.messaging.outbox.unpublished.oldest.age";

    private final OutboxRepository repository = mock(OutboxRepository.class);
    private final OutboxMetrics metrics = new OutboxMetrics(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    private final Logger metricsLogger = (Logger) LoggerFactory.getLogger(OutboxMetrics.class);
    private final Logger gaugeLogger = (Logger) LoggerFactory.getLogger(DefaultGauge.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private Level previousGaugeLevel;
    private SimpleMeterRegistry registry;

    @BeforeEach
    void captureGaugeLogs() {
        previousGaugeLevel = gaugeLogger.getLevel();
        gaugeLogger.setLevel(Level.DEBUG);
        logs.start();
        metricsLogger.addAppender(logs);
        gaugeLogger.addAppender(logs);
    }

    @AfterEach
    void cleanUp() {
        gaugeLogger.detachAppender(logs);
        metricsLogger.detachAppender(logs);
        logs.stop();
        gaugeLogger.setLevel(previousGaugeLevel);
        registry.close();
    }

    @Test
    @DisplayName("count 게이지는 읽을 때마다 한 번 조회해 정상 0과 양수를 반환한다")
    void countsUnpublishedRows() {
        registry = new SimpleMeterRegistry();
        when(repository.countByPublishedAtIsNull()).thenReturn(0L, 7L);
        metrics.bindTo(registry);
        Gauge count = registry.get(COUNT).gauge();

        assertThat(count.getId().getDescription()).isEqualTo("발행되지 않은 outbox 행 수");
        verifyNoInteractions(repository);
        assertThat(count.value()).isZero();
        verify(repository).countByPublishedAtIsNull();
        assertThat(count.value()).isEqualTo(7);
        assertThat(registry.find(COUNT_FAILURES).counter()).isNull();
        verify(repository, times(2)).countByPublishedAtIsNull();
    }

    @Test
    @DisplayName("조회 실패마다 원문 로그 없이 NaN과 고정 카운터를 기록하고 복구 뒤 누계를 유지한다")
    void recordsEachFailedReadAndRecovers() {
        registry = new SimpleMeterRegistry();
        when(repository.countByPublishedAtIsNull())
            .thenThrow(new IllegalStateException("synthetic count query failure"), new IllegalArgumentException("synthetic second query failure"))
            .thenReturn(5L);
        when(repository.findOldestUnpublishedAvailableAt()).thenReturn(NOW.minusMillis(1250));
        metrics.bindTo(registry);
        Gauge count = registry.get(COUNT).gauge();

        assertThat(count.value()).isNaN();
        Counter failures = registry.get(COUNT_FAILURES).counter();
        assertThat(failures.count()).isEqualTo(1);
        Gauge age = registry.get(AGE).gauge();
        assertThat(age.getId().getBaseUnit()).isEqualTo("seconds");
        assertThat(age.value()).isEqualTo(1.25);
        assertThat(count.value()).isNaN();
        assertThat(failures.count()).isEqualTo(2);
        assertThat(count.value()).isEqualTo(5);
        assertThat(failures.count()).isEqualTo(2);
        assertThat(registry.find(COUNT_FAILURES).counters()).containsExactly(failures);
        assertThat(failures.getId().getTags()).isEmpty();
        assertThat(registry.find(AGE + ".observation.failed.total").counter()).isNull();
        verify(repository, times(3)).countByPublishedAtIsNull();
        verify(repository).findOldestUnpublishedAvailableAt();
        assertNoRawFailureLogs("synthetic count query failure", "synthetic second query failure");
    }

    @Test
    @DisplayName("카운터 조회나 증가가 실패해도 게이지는 원문 로그 없이 NaN을 반환한다")
    void recordingFailureAlsoReturnsUnavailable() {
        registry = spy(new SimpleMeterRegistry());
        Counter failures = mock(Counter.class);
        doThrow(new IllegalStateException("synthetic counter lookup failure"))
            .doReturn(failures)
            .when(registry).counter(COUNT_FAILURES);
        doThrow(new IllegalStateException("synthetic counter increment failure")).when(failures).increment();
        when(repository.countByPublishedAtIsNull()).thenThrow(new IllegalStateException("synthetic count query failure"));
        metrics.bindTo(registry);
        Gauge count = registry.get(COUNT).gauge();

        assertThat(count.value()).isNaN();
        assertThat(count.value()).isNaN();
        verify(registry, times(2)).counter(COUNT_FAILURES);
        verify(failures).increment();
        verify(repository, times(2)).countByPublishedAtIsNull();
        assertNoRawFailureLogs("synthetic count query failure", "synthetic counter lookup failure", "synthetic counter increment failure");
    }

    private void assertNoRawFailureLogs(String... exceptionMessages) {
        assertThat(logs.list).allSatisfy(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain(exceptionMessages).doesNotContain("Failed to apply the value function");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }
}
