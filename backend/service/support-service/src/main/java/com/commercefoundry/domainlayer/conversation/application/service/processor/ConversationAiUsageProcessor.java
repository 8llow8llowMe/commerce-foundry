package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiUsagePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Group;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Status;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ConversationAiUsageProcessor {

    private final ConversationAiUsagePort source;

    public Map<LocalDate, ConversationAiUsage> read(List<ConversationDailyMetrics> snapshots) {
        if (snapshots.isEmpty()) {
            return Map.of();
        }

        var cutoffs = snapshots.stream().collect(Collectors.toMap(ConversationDailyMetrics::metricDate, ConversationDailyMetrics::asOf));
        var observed = source.read(cutoffs);
        return snapshots.stream().collect(Collectors.toMap(ConversationDailyMetrics::metricDate,
            snapshot -> observed.map(days -> toUsage(days.get(snapshot.metricDate())))
                .orElseGet(() -> new ConversationAiUsage(Status.UNAVAILABLE, null))));
    }

    private static ConversationAiUsage toUsage(List<Group> groups) {
        return new ConversationAiUsage(groups.isEmpty() ? Status.UNOBSERVED : Status.OBSERVED, groups);
    }
}
