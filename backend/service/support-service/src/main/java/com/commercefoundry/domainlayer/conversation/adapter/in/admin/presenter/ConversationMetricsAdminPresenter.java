package com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.AiUsage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.CostGroup;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Day;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Tokens;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class ConversationMetricsAdminPresenter {

    public ConversationMetricsAdminResponse toResponse(
        LocalDate from, LocalDate to, ZoneId zone, List<ConversationDailyMetrics> snapshots, Map<LocalDate, ConversationAiUsage> aiUsage
    ) {
        var byDate = snapshots.stream().collect(Collectors.toMap(ConversationDailyMetrics::metricDate, Function.identity()));
        var days = from.datesUntil(to).map(date -> toDay(date, byDate.get(date), aiUsage.get(date))).toList();
        return new ConversationMetricsAdminResponse(from, to, zone.getId(), days);
    }

    private Day toDay(LocalDate date, ConversationDailyMetrics snapshot, ConversationAiUsage aiUsage) {
        if (snapshot == null) {
            return new Day(date, null, null, null, null, null, null, null, null, null, null, null, null,
                new AiUsage(AiUsage.Status.NOT_AGGREGATED, null, null));
        }

        var counts = snapshot.counts();
        return new Day(date, snapshot.asOf(), counts.receivedCount(), counts.handoffRequestedCount(),
            counts.handoffRate(), counts.terminalCount(), counts.resolvedCount(), counts.closedCount(),
            counts.unconfirmedAiClosureCandidateCount(), null, null, null, null, toAiUsage(aiUsage));
    }

    private AiUsage toAiUsage(ConversationAiUsage usage) {
        var groups = usage.groups() == null ? null : usage.groups().stream().map(this::toCostGroup).toList();
        return new AiUsage(AiUsage.Status.valueOf(usage.status().name()), groups, usage.capturedAt());
    }

    private CostGroup toCostGroup(ConversationAiUsage.Group group) {
        var measured = group.measuredTokens();
        Tokens tokens = measured == null ? null : new Tokens(measured.inputTokens(), measured.outputTokens(),
            measured.cacheCreationInputTokens(), measured.cacheReadInputTokens());
        return new CostGroup(group.feature(), group.provider(), group.model(), group.costCurrency(), tokens,
            group.settledCostMicros(), group.measuredCostMicros(), group.estimatedSettledCostMicros(), group.pendingEstimateMicros());
    }
}
