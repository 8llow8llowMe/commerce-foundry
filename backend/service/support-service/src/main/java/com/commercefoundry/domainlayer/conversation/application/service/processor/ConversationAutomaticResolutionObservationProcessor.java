package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort;
import com.commercefoundry.domainlayer.conversation.application.support.ConversationMetricsTimestamp;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolutionCounts;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** AI 자동 해결 관측 (#1783, support-conversation-guide.md "재문의 기간과 자동 해결률 결정"). 분모와 분자를 질의 하나로 센다. */
@Service
@RequiredArgsConstructor
public class ConversationAutomaticResolutionObservationProcessor {
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    private final ConversationMetricsReadPort metricsPort;

    /**
     * 새 읽기 스냅숏에서 첫 종료가 {@code [from, to)} 이고 {@code observationDays} × 24시간이 {@code asOf} 까지 지난 대화를 센다.
     * 입력 범위와 저장 시각 경계는 {@link ConversationRecontactObservationProcessor#read} 와 같고, 벗어나면 {@code SUPPORT_123} 이다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public ConversationAutomaticResolutionCounts read(Instant from, Instant to, Instant asOf, int observationDays) {
        if (from == null || to == null || asOf == null || observationDays <= 0
            || ConversationMetricsTimestamp.outsideTimestampRange(from) || ConversationMetricsTimestamp.outsideTimestampRange(to)
            || ConversationMetricsTimestamp.outsideTimestampRange(asOf)
            || !from.isBefore(to) || Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        Instant storedFrom = ConversationMetricsTimestamp.ceilToMicros(from);
        // 배타적 저장 시각 경계와 달리 관측 완료 여부는 원래 컷오프까지의 경과를 본다.
        Instant latestMatureTerminal = asOf.truncatedTo(ChronoUnit.MICROS).minus(Duration.ofDays(observationDays));
        if (latestMatureTerminal.isBefore(storedFrom)) {
            return new ConversationAutomaticResolutionCounts(0, 0);
        }
        return metricsPort.countAutomaticResolution(storedFrom, ConversationMetricsTimestamp.ceilToMicros(to),
            ConversationMetricsTimestamp.ceilToMicros(asOf), latestMatureTerminal);
    }
}
