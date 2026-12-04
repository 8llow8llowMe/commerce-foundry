package com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Day;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class ConversationMetricsAdminPresenter {

    public ConversationMetricsAdminResponse toResponse(LocalDate from, LocalDate to, ZoneId zone, List<ConversationDailyMetrics> snapshots) {
        var byDate = snapshots.stream().collect(Collectors.toMap(ConversationDailyMetrics::metricDate, Function.identity()));
        var days = from.datesUntil(to).map(date -> toDay(date, byDate.get(date))).toList();
        return new ConversationMetricsAdminResponse(from, to, zone.getId(), days);
    }

    private Day toDay(LocalDate date, ConversationDailyMetrics snapshot) {
        if (snapshot == null) {
            return new Day(date, null, null, null, null, null, null, null, null, null, null, null, null);
        }

        var counts = snapshot.counts();
        return new Day(date, snapshot.asOf(), counts.receivedCount(), counts.handoffRequestedCount(),
            counts.handoffRate(), counts.terminalCount(), counts.resolvedCount(), counts.closedCount(),
            counts.unconfirmedAiClosureCandidateCount(), null, null, null, null);
    }
}
