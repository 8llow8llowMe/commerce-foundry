package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAgentFirstResponse;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationAgentFirstResponseFacade {
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    private final ConversationMetricsProcessor metricsProcessor;

    /** 접수와 답변의 저장 시각을 같은 읽기 스냅숏에서 관측한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public ConversationAgentFirstResponse read(Instant from, Instant to, Instant asOf) {
        if (from == null || to == null || asOf == null
            || ConversationMetricsTime.outsideTimestampRange(from) || ConversationMetricsTime.outsideTimestampRange(to)
            || ConversationMetricsTime.outsideTimestampRange(asOf) || !from.isBefore(to)
            || Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        return observeInSnapshot(ConversationMetricsTime.ceilToMicros(from), ConversationMetricsTime.ceilToMicros(to),
            ConversationMetricsTime.ceilToMicros(asOf));
    }

    /** 서울 기준일의 기존 상담 건수와 첫 상담원 응답을 하나의 읽기 스냅숏에서 집계한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public DailyObservation readDaily(LocalDate metricDate, Instant asOf) {
        var window = ConversationMetricsTime.dailyWindow(metricDate, asOf);
        var counts = metricsProcessor.countInSnapshot(window.from(), window.to(), window.exclusiveCutoff());
        return new DailyObservation(metricDate, window.exclusiveCutoff(), counts,
            observeInSnapshot(window.from(), window.to(), window.exclusiveCutoff()));
    }

    ConversationAgentFirstResponse observeInSnapshot(Instant storedFrom, Instant storedTo, Instant storedAsOf) {
        var timing = metricsProcessor.observeAgentResponseInSnapshot(storedFrom, storedTo, storedAsOf);
        return new ConversationAgentFirstResponse(timing.measuredCount(), timing.unansweredCount(), timing.inconsistentTimestampCount(),
            timing.totalResponseMicros());
    }

    public record DailyObservation(LocalDate metricDate, Instant asOf, ConversationMetricsCounts counts,
                                   ConversationAgentFirstResponse firstResponse) {
    }
}
