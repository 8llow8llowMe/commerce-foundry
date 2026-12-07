package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiUsagePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Group;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Status;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ConversationAiUsageProcessor {

    private final ConversationAiUsagePort source;

    public Optional<List<Group>> observe(LocalDate date, Instant cutoff) {
        return source.read(Map.of(date, cutoff)).map(days -> days.get(date));
    }

    public Map<LocalDate, ConversationAiUsage> read(List<ConversationDailyMetrics> snapshots) {
        var uncaptured = snapshots.stream().filter(snapshot -> snapshot.aiUsageObservation() == null)
            .collect(Collectors.toMap(ConversationDailyMetrics::metricDate, ConversationDailyMetrics::asOf));
        Map<LocalDate, List<Group>> live = uncaptured.isEmpty() ? Map.of() : source.read(uncaptured).orElseGet(Map::of);

        return snapshots.stream().collect(Collectors.toMap(ConversationDailyMetrics::metricDate, snapshot -> {
            var saved = snapshot.aiUsageObservation();
            return saved == null ? toUsage(live.get(snapshot.metricDate()), null) : toUsage(saved.groups(), saved.capturedAt());
        }));
    }

    private static ConversationAiUsage toUsage(List<Group> groups, Instant capturedAt) {
        if (groups == null) {
            return new ConversationAiUsage(Status.UNAVAILABLE, null, null);
        }
        return new ConversationAiUsage(groups.isEmpty() ? Status.UNOBSERVED : Status.OBSERVED, groups, capturedAt);
    }
}
