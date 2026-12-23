package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationResolutionEvidence;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationResolutionEvidenceFacade {
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    private final ConversationMetricsProcessor metricsProcessor;

    /** 최초 종료 전이와 상담원 답변의 관측 증거를 한 읽기 스냅숏에서 집계한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public ConversationResolutionEvidence read(Instant from, Instant to, Instant asOf) {
        if (from == null || to == null || asOf == null
            || ConversationMetricsTime.outsideTimestampRange(from) || ConversationMetricsTime.outsideTimestampRange(to)
            || ConversationMetricsTime.outsideTimestampRange(asOf) || !from.isBefore(to)
            || Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        Instant storedFrom = ConversationMetricsTime.ceilToMicros(from);
        Instant storedTo = ConversationMetricsTime.ceilToMicros(to);
        Instant storedAsOf = ConversationMetricsTime.ceilToMicros(asOf);
        if (!storedFrom.isBefore(storedTo) || !storedFrom.isBefore(storedAsOf)) {
            return new ConversationResolutionEvidence(0, 0, 0, 0, 0, 0);
        }
        return metricsProcessor.readResolutionEvidence(storedFrom, storedTo, storedAsOf);
    }
}
