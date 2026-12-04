package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationMetricsRepository;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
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
    public TerminalQueryResult countTerminals(Instant from, Instant to, Instant asOf) {
        var counts = metricsRepository.countTerminals(from, to, asOf);
        return new TerminalQueryResult(counts.getResolvedCount(), counts.getClosedCount(), counts.getUnconfirmedAiClosureCandidateCount());
    }
}
