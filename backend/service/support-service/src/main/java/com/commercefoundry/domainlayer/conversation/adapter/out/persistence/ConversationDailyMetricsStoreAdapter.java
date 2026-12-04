package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationDailyMetricsRepository;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationDailyMetricsStorePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ConversationDailyMetricsStoreAdapter implements ConversationDailyMetricsStorePort {
    private final ConversationDailyMetricsRepository repository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ConversationDailyMetrics replaceUnlessNewer(ConversationDailyMetrics snapshot) {
        var counts = snapshot.counts();
        int changed = repository.replaceUnlessNewer(snapshot.metricDate(), snapshot.asOf(),
            counts.receivedCount(), counts.handoffRequestedCount(), counts.resolvedCount(), counts.closedCount(),
            counts.unconfirmedAiClosureCandidateCount());
        if (changed == 1) {
            return snapshot;
        }
        var stored = repository.findById(snapshot.metricDate()).orElseThrow();
        return new ConversationDailyMetrics(stored.getMetricDate(), stored.getAsOf(),
            new ConversationMetricsCounts(stored.getReceivedCount(), stored.getHandoffRequestedCount(),
                stored.getResolvedCount(), stored.getClosedCount(), stored.getUnconfirmedAiClosureCandidateCount()));
    }
}
