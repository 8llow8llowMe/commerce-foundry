package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationDailyMetricsUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationDailyMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ConversationDailyMetricsFacade implements ConversationDailyMetricsUseCase {
    // 현재 합의된 예산 달력. 시간대 변경은 저장 키의 데이터 이행과 함께 결정한다.
    private static final ZoneId METRICS_ZONE = ZoneId.of("Asia/Seoul");
    private static final int MAX_ATTEMPTS = 3;

    private final ConversationDailyMetricsProcessor processor;

    @Override
    public ConversationDailyMetrics rebuild(LocalDate metricDate, Instant asOf) {
        Objects.requireNonNull(metricDate, "metricDate");
        Objects.requireNonNull(asOf, "asOf");
        if (metricDate.getYear() < 1 || metricDate.getYear() > 9999 || ConversationMetricsTime.outsideTimestampRange(asOf)) {
            throw new IllegalArgumentException("집계 날짜와 관측 기준 시각은 0001년부터 9999년 범위여야 합니다.");
        }

        Instant from = metricDate.atStartOfDay(METRICS_ZONE).toInstant();
        Instant to = metricDate.plusDays(1).atStartOfDay(METRICS_ZONE).toInstant();
        Instant cutoff = ConversationMetricsTime.ceilToMicros(asOf);

        // 동시 쓰기 충돌 이후에는 원천부터 다시 읽는다. 각 시도는 새 트랜잭션이다.
        for (int attempt = 1; ; attempt++) {
            try {
                return processor.rebuild(metricDate, from, to, cutoff);
            } catch (ConcurrencyFailureException conflict) {
                if (attempt == MAX_ATTEMPTS) {
                    throw conflict;
                }
            }
        }
    }
}
