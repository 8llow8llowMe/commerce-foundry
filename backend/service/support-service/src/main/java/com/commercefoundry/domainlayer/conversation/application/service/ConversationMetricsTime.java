package com.commercefoundry.domainlayer.conversation.application.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

final class ConversationMetricsTime {
    // 시간대 변경은 저장 키의 데이터 이행과 함께 결정한다.
    static final ZoneId DAILY_ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant MIN_TIMESTAMP = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant MAX_TIMESTAMP = Instant.parse("9999-12-31T23:59:59.999999Z");

    private ConversationMetricsTime() {
    }

    static boolean outsideTimestampRange(Instant timestamp) {
        return timestamp.isBefore(MIN_TIMESTAMP) || timestamp.isAfter(MAX_TIMESTAMP);
    }

    // PostgreSQL 저장 시각에 대한 반열린 경계를 보존한다.
    static Instant ceilToMicros(Instant timestamp) {
        Instant truncated = timestamp.truncatedTo(ChronoUnit.MICROS);
        return timestamp.equals(truncated) ? truncated : truncated.plus(1, ChronoUnit.MICROS);
    }
}
