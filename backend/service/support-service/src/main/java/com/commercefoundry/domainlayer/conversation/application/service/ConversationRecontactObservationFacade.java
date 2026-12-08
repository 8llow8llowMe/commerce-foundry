package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor.RecontactCandidate;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactRate;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationRecontactObservationFacade {
    private static final Duration MAX_WINDOW = Duration.ofDays(31);
    private static final int BATCH_SIZE = 500;

    private final ConversationMetricsProcessor metricsProcessor;
    private final GuestSessionProcessor guestSessionProcessor;

    /** 대화와 비회원 세션의 관측 조건을 같은 DB 스냅숏에서 판정한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public Counts read(Instant from, Instant to, Instant asOf, int observationDays) {
        if (from == null || to == null || asOf == null || observationDays <= 0
            || ConversationMetricsTime.outsideTimestampRange(from) || ConversationMetricsTime.outsideTimestampRange(to)
            || ConversationMetricsTime.outsideTimestampRange(asOf)
            || !from.isBefore(to) || Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        Instant storedFrom = ConversationMetricsTime.ceilToMicros(from);
        Instant storedTo = ConversationMetricsTime.ceilToMicros(to);
        Instant storedAsOf = ConversationMetricsTime.ceilToMicros(asOf);
        Duration observationWindow = Duration.ofDays(observationDays);
        Instant latestMatureTerminal = asOf.truncatedTo(ChronoUnit.MICROS).minus(observationWindow);
        if (storedFrom.equals(storedTo) || latestMatureTerminal.isBefore(storedFrom)) {
            return new Counts(0, 0);
        }

        long eligibleTerminalCount = 0;
        long recontactedCount = 0;
        long afterTerminalId = 0;
        List<RecontactCandidate> batch;
        do {
            batch = metricsProcessor.findRecontactCandidates(storedFrom, storedTo, storedAsOf, latestMatureTerminal,
                observationWindow.toSeconds(), afterTerminalId, BATCH_SIZE);
            var guestSessionIds = batch.stream().map(RecontactCandidate::guestSessionId).filter(Objects::nonNull).collect(Collectors.toSet());
            var observationEnds = guestSessionProcessor.observationUntil(guestSessionIds);
            for (RecontactCandidate candidate : batch) {
                if (candidate.guestSessionId() != null) {
                    Instant observationEnd = observationEnds.get(candidate.guestSessionId());
                    if (observationEnd == null || observationEnd.isBefore(candidate.terminalAt().plus(observationWindow))) {
                        continue;
                    }
                }
                eligibleTerminalCount++;
                if (candidate.recontacted()) {
                    recontactedCount++;
                }
            }
            if (batch.size() == BATCH_SIZE) {
                afterTerminalId = batch.getLast().terminalId();
            }
        } while (batch.size() == BATCH_SIZE);
        return new Counts(eligibleTerminalCount, recontactedCount);
    }

    public record Counts(long eligibleTerminalCount, long recontactedCount) {
        public Optional<ConversationRecontactRate> recontactRate() {
            return ConversationRecontactRate.fromCounts(recontactedCount, eligibleTerminalCount);
        }
    }
}
