package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactObservationProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAgentFirstResponse;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationFirstResponseTiming;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@TestComponent
@RequiredArgsConstructor
public class ConversationDailyQualityObservationTestSupport {

    private final ConversationMetricsProcessor metrics;
    private final ConversationAgentFirstResponseFacade firstResponse;
    private final ConversationRecontactObservationProcessor recontact;
    private final GuestSessionProcessor guestSessionProcessor;

    /** 접수와 최초 종료의 일별 지표를 하나의 읽기 스냅숏에서 대조한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public DailyObservation read(LocalDate metricDate, Instant asOf, int observationDays) {
        var window = ConversationMetricsTime.dailyWindow(metricDate, asOf);
        if (observationDays <= 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        var counts = metrics.countInSnapshot(window.from(), window.to(), window.exclusiveCutoff());
        var responses = firstResponse.observeInSnapshot(window.from(), window.to(), window.exclusiveCutoff());
        var aiResponses = metrics.observeAiResponseInSnapshot(window.from(), window.to(), window.exclusiveCutoff());
        var recontacts = recontact.observeInSnapshot(window.from(), window.to(), window.exclusiveCutoff(), asOf, observationDays,
            guestSessionProcessor::observationUntil);
        return new DailyObservation(metricDate, asOf, observationDays, counts, responses, aiResponses, recontacts);
    }

    public record DailyObservation(LocalDate metricDate, Instant asOf, int observationDays, ConversationMetricsCounts counts,
                                   ConversationAgentFirstResponse firstResponse, ConversationFirstResponseTiming aiFirstResponse,
                                   ConversationRecontactCounts recontact) {
    }
}
