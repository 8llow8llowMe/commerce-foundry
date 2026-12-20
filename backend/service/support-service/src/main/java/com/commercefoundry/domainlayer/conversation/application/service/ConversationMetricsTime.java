package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.support.ConversationMetricsTimestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** 서울 날짜에 귀속되는 상담 지표의 조회 경계. */
public final class ConversationMetricsTime {
    // 시간대 변경은 저장 키의 데이터 이행과 함께 결정한다.
    static final ZoneId DAILY_ZONE = ZoneId.of("Asia/Seoul");

    private ConversationMetricsTime() {
    }

    public static boolean outsideTimestampRange(Instant timestamp) {
        return ConversationMetricsTimestamp.outsideTimestampRange(timestamp);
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

    public static Instant ceilToMicros(Instant timestamp) {
        return ConversationMetricsTimestamp.ceilToMicros(timestamp);
    }
}
