package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** 상담 지표의 시각 경계. 재문의 관측 Processor 도 같은 범위 · 올림을 쓰도록 두 함수만 공개한다. */
public final class ConversationMetricsTime {
    // 시간대 변경은 저장 키의 데이터 이행과 함께 결정한다.
    static final ZoneId DAILY_ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant MIN_TIMESTAMP = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant MAX_TIMESTAMP = Instant.parse("9999-12-31T23:59:59.999999Z");

    private ConversationMetricsTime() {
    }

    public static boolean outsideTimestampRange(Instant timestamp) {
        return timestamp.isBefore(MIN_TIMESTAMP) || timestamp.isAfter(MAX_TIMESTAMP);
    }

    static DailyWindow dailyWindow(LocalDate metricDate, Instant asOf) {
        if (metricDate == null || metricDate.getYear() < 1 || metricDate.getYear() > 9999) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_DATE_WINDOW);
        }
        if (asOf == null || outsideTimestampRange(asOf)) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }
        return new DailyWindow(metricDate.atStartOfDay(DAILY_ZONE).toInstant(),
            metricDate.plusDays(1).atStartOfDay(DAILY_ZONE).toInstant(), ceilToMicros(asOf));
    }

    record DailyWindow(Instant from, Instant to, Instant exclusiveCutoff) {
    }

    // PostgreSQL 저장 시각에 대한 반열린 경계를 보존한다.
    public static Instant ceilToMicros(Instant timestamp) {
        Instant truncated = timestamp.truncatedTo(ChronoUnit.MICROS);
        return timestamp.equals(truncated) ? truncated : truncated.plus(1, ChronoUnit.MICROS);
    }
}
