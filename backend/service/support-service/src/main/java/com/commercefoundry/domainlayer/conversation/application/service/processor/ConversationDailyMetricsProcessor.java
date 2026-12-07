package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationDailyMetricsStorePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Observation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationDailyMetricsProcessor {
    private final ConversationMetricsProcessor metrics;
    private final ConversationDailyMetricsStorePort store;

    @Transactional(readOnly = true)
    public List<ConversationDailyMetrics> read(LocalDate from, LocalDate to) {
        return store.findByDateRange(from, to);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public ConversationDailyMetrics rebuild(LocalDate metricDate, Instant from, Instant to, Instant cutoff, Observation observation) {
        var counts = metrics.countInSnapshot(from, to, cutoff);
        return store.replaceUnlessNewer(new ConversationDailyMetrics(metricDate, cutoff, counts, observation));
    }
}
