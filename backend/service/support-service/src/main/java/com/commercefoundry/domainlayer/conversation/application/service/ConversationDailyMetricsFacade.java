package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationDailyMetricsUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiUsageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationDailyMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Observation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationDailyMetricsFacade implements ConversationDailyMetricsUseCase {
    private static final int MAX_ATTEMPTS = 3;

    private final ConversationDailyMetricsProcessor processor;
    private final ConversationAiUsageProcessor aiUsage;
    private final Clock clock;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ConversationDailyMetrics rebuild(LocalDate metricDate, Instant asOf) {
        Objects.requireNonNull(metricDate, "metricDate");
        Objects.requireNonNull(asOf, "asOf");
        if (metricDate.getYear() < 1 || metricDate.getYear() > 9999 || ConversationMetricsTime.outsideTimestampRange(asOf)) {
            throw new IllegalArgumentException("집계 날짜와 관측 기준 시각은 0001년부터 9999년 범위여야 합니다.");
        }

        Instant from = metricDate.atStartOfDay(ConversationMetricsTime.DAILY_ZONE).toInstant();
        Instant to = metricDate.plusDays(1).atStartOfDay(ConversationMetricsTime.DAILY_ZONE).toInstant();
        Instant cutoff = ConversationMetricsTime.ceilToMicros(asOf);
        // 원장 요청 중에는 상담 DB 트랜잭션을 열지 않는다. 쓰기 재시도는 이 관측을 그대로 사용한다.
        Observation observation = aiUsage.observe(metricDate, cutoff)
            .map(groups -> new Observation(clock.instant().truncatedTo(ChronoUnit.MICROS), groups))
            .orElse(null);

        // 동시 쓰기 충돌 이후에는 원천부터 다시 읽는다. 각 시도는 새 트랜잭션이다.
        for (int attempt = 1; ; attempt++) {
            try {
                return processor.rebuild(metricDate, from, to, cutoff, observation);
            } catch (ConcurrencyFailureException conflict) {
                if (attempt == MAX_ATTEMPTS) {
                    throw conflict;
                }
            }
        }
    }
}
