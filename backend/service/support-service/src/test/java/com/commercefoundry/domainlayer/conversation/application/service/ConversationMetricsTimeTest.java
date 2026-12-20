package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ConversationMetricsTimeTest {

    @Test
    void acceptsTheTimestampLimitsButRejectsTheAdjacentNanoseconds() {
        Instant first = Instant.parse("0001-01-01T00:00:00Z");
        Instant last = Instant.parse("9999-12-31T23:59:59.999999Z");

        assertThat(ConversationMetricsTime.outsideTimestampRange(first)).isFalse();
        assertThat(ConversationMetricsTime.outsideTimestampRange(last)).isFalse();
        assertThat(ConversationMetricsTime.outsideTimestampRange(first.minusNanos(1))).isTrue();
        assertThat(ConversationMetricsTime.outsideTimestampRange(last.plusNanos(1))).isTrue();
    }

    @Test
    void keepsAnExactMicrosecondAndRoundsAcrossTheSeoulDayBoundary() {
        Instant beforeMidnight = Instant.parse("2026-01-31T14:59:59.999999Z");
        Instant midnight = Instant.parse("2026-01-31T15:00:00Z");

        assertThat(ConversationMetricsTime.ceilToMicros(beforeMidnight)).isEqualTo(beforeMidnight);
        assertThat(ConversationMetricsTime.dailyWindow(LocalDate.of(2026, 1, 31), midnight.minusNanos(1)))
            .isEqualTo(new ConversationMetricsTime.DailyWindow(
                Instant.parse("2026-01-30T15:00:00Z"), midnight, midnight));
    }

    @Test
    void distinguishesInvalidMetricDatesFromInvalidObservationTimestamps() {
        Instant asOf = Instant.parse("2026-02-01T00:00:00Z");
        LocalDate metricDate = LocalDate.of(2026, 1, 31);

        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> ConversationMetricsTime.dailyWindow(LocalDate.of(0, 1, 1), asOf))
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_DATE_WINDOW));
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> ConversationMetricsTime.dailyWindow(metricDate, Instant.parse("+10000-01-01T00:00:00Z")))
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_WINDOW));
    }
}
