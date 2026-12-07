package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationDailyMetricsEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationDailyMetricsRepository;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationDailyMetricsStorePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Observation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ConversationDailyMetricsStoreAdapter implements ConversationDailyMetricsStorePort {
    private final ConversationDailyMetricsRepository repository;

    @Override
    public List<ConversationDailyMetrics> findByDateRange(LocalDate from, LocalDate to) {
        return repository.findByMetricDateGreaterThanEqualAndMetricDateLessThan(from, to).stream()
            .map(ConversationDailyMetricsStoreAdapter::toDomain)
            .toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ConversationDailyMetrics replaceUnlessNewer(ConversationDailyMetrics snapshot) {
        var counts = snapshot.counts();
        repository.replaceUnlessNewer(snapshot.metricDate(), snapshot.asOf(),
            counts.receivedCount(), counts.handoffRequestedCount(), counts.resolvedCount(), counts.closedCount(),
            counts.unconfirmedAiClosureCandidateCount());

        // The upsert holds the daily row lock until commit. Persist JSON through the managed entity in the same transaction.
        var stored = repository.findById(snapshot.metricDate()).orElseThrow();
        var observation = snapshot.aiUsageObservation();
        if (observation != null && stored.getAsOf().equals(snapshot.asOf()) && stored.getAiUsageCapturedAt() == null) {
            stored.captureAiUsage(observation);
        }
        return toDomain(stored);
    }

    private static ConversationDailyMetrics toDomain(ConversationDailyMetricsEntity stored) {
        Observation observation = stored.getAiUsageCapturedAt() == null ? null
            : new Observation(stored.getAiUsageCapturedAt(), stored.getAiUsageGroups());
        return new ConversationDailyMetrics(stored.getMetricDate(), stored.getAsOf(),
            new ConversationMetricsCounts(stored.getReceivedCount(), stored.getHandoffRequestedCount(),
                stored.getResolvedCount(), stored.getClosedCount(), stored.getUnconfirmedAiClosureCandidateCount()), observation);
    }
}
