package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactObservationProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationRecontactObservationFacade {
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    private final ConversationRecontactObservationProcessor recontact;
    private final GuestSessionProcessor guestSessionProcessor;

    /** 대화와 비회원 세션의 관측 조건을 같은 DB 스냅숏에서 판정한다. 관측 로직은 어드민 일별 지표와 공유하는 Processor 에 있다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public ConversationRecontactCounts read(Instant from, Instant to, Instant asOf, int observationDays) {
        if (from == null || to == null || asOf == null || observationDays <= 0
            || ConversationMetricsTime.outsideTimestampRange(from) || ConversationMetricsTime.outsideTimestampRange(to)
            || ConversationMetricsTime.outsideTimestampRange(asOf)
            || !from.isBefore(to) || Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        return recontact.observeInSnapshot(ConversationMetricsTime.ceilToMicros(from), ConversationMetricsTime.ceilToMicros(to),
            ConversationMetricsTime.ceilToMicros(asOf), asOf, observationDays, guestSessionProcessor::observationUntil);
    }
}
