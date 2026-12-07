package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 서울 기준일의 마지막 집계. 종료 이벤트가 없는 이탈은 관측할 수 없고, 최초 종료 건수나
 * AI 미확인 종료 후보는 자동 해결률·재문의율의 분모를 대신할 수 없다.
 */
public record ConversationDailyMetrics(
    LocalDate metricDate, Instant asOf, ConversationMetricsCounts counts, ConversationAiUsage.Observation aiUsageObservation
) {
    public ConversationDailyMetrics(LocalDate metricDate, Instant asOf, ConversationMetricsCounts counts) {
        this(metricDate, asOf, counts, null);
    }
}
