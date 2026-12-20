package com.commercefoundry.domainlayer.conversation.application.support;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** 상담 지표가 사용하는 PostgreSQL 저장 시각의 범위와 정밀도. */
public final class ConversationMetricsTimestamp {

    private static final Instant MIN_TIMESTAMP = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant MAX_TIMESTAMP = Instant.parse("9999-12-31T23:59:59.999999Z");

    private ConversationMetricsTimestamp() {
    }

    public static boolean outsideTimestampRange(Instant timestamp) {
        return timestamp.isBefore(MIN_TIMESTAMP) || timestamp.isAfter(MAX_TIMESTAMP);
    }

    // PostgreSQL 저장 시각에 대한 반열린 경계를 보존한다.
    public static Instant ceilToMicros(Instant timestamp) {
        Instant truncated = timestamp.truncatedTo(ChronoUnit.MICROS);
        return timestamp.equals(truncated) ? truncated : truncated.plus(1, ChronoUnit.MICROS);
    }
}
