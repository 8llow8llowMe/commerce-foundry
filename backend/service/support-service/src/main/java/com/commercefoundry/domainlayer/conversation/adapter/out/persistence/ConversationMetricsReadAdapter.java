package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationMetricsRepository;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationResolutionEvidence;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ConversationMetricsReadAdapter implements ConversationMetricsReadPort {
    private final ConversationMetricsRepository metricsRepository;

    @Override
    public ReceiptQueryResult countReceipts(Instant from, Instant to, Instant asOf) {
        var counts = metricsRepository.countReceipts(from, to, asOf);
        return new ReceiptQueryResult(counts.getReceivedCount(), counts.getHandoffRequestedCount());
    }

    @Override
    public List<AgentResponseSampleQueryResult> findAgentResponseSamples(Instant from, Instant to, Instant asOf, long afterReceiptId, int limit) {
        return metricsRepository.findAgentResponseSamples(from, to, asOf, afterReceiptId, Limit.of(limit)).stream()
            .map(row -> new AgentResponseSampleQueryResult(row.getReceiptId(), row.getReceivedAt(), row.getFirstAgentAt()))
            .toList();
    }

    @Override
    public List<RecontactCandidateQueryResult> findRecontactCandidates(Instant from, Instant to, Instant asOf, Instant latestMatureTerminal,
                                                                     long windowSeconds, long afterTerminalId, int limit) {
        return metricsRepository.findRecontactCandidates(from, to, asOf, latestMatureTerminal, windowSeconds, afterTerminalId, Limit.of(limit))
            .stream()
            .map(row -> new RecontactCandidateQueryResult(row.getTerminalId(), row.getGuestSessionId(), row.getTerminalAt(), row.getRecontacted()))
            .toList();
    }

    @Override
    public ConversationResolutionEvidence countResolutionEvidence(Instant from, Instant to, Instant asOf) {
        var counts = metricsRepository.countResolutionEvidence(from, to, asOf);
        return new ConversationResolutionEvidence(counts.getTerminalCount(), counts.getOperatorResolvedCount(),
            counts.getTerminalWithAgentMessageCount());
    }

    @Override
    public TerminalQueryResult countTerminals(Instant from, Instant to, Instant asOf) {
        var counts = metricsRepository.countTerminals(from, to, asOf);
        return new TerminalQueryResult(counts.getResolvedCount(), counts.getClosedCount(), counts.getUnconfirmedAiClosureCandidateCount());
    }
}
