package com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.AiResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.AiUsage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.AutomaticResolution;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.CostGroup;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Day;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Recontact;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Tokens;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiResponse;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolution;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class ConversationMetricsAdminPresenter {

    /**
     * 요청 기간의 모든 날짜를 담는다. {@code aiResponse} · {@code recontact} · {@code automaticResolution} 은 Facade 가 [from, to) 의 모든 날짜를 채워 넘긴다고 가정한다(스냅숏만 빠질 수 있다).
     */
    public ConversationMetricsAdminResponse toResponse(
        LocalDate from, LocalDate to, ZoneId zone, List<ConversationDailyMetrics> snapshots, Map<LocalDate, ConversationAiUsage> aiUsage,
        Map<LocalDate, ConversationAiResponse> aiResponse, Map<LocalDate, ConversationRecontact> recontact,
        Map<LocalDate, ConversationAutomaticResolution> automaticResolution
    ) {
        var byDate = snapshots.stream().collect(Collectors.toMap(ConversationDailyMetrics::metricDate, Function.identity()));
        var days = from.datesUntil(to).map(date -> toDay(date, byDate.get(date), aiUsage.get(date), toAiResponse(aiResponse.get(date)),
            recontact.get(date), automaticResolution.get(date))).toList();
        return new ConversationMetricsAdminResponse(from, to, zone.getId(), days);
    }

    /** 자동 해결률과 재문의율은 스냅숏과 무관하게 관측된 날만 값이 있다. */
    private Day toDay(LocalDate date, ConversationDailyMetrics snapshot, ConversationAiUsage aiUsage, AiResponse aiResponse,
                      ConversationRecontact recontact, ConversationAutomaticResolution automaticResolution) {
        var recontactRate = recontact.rate();
        var automaticResolutionRate = automaticResolution.rate();
        if (snapshot == null) {
            return new Day(date, null, null, null, null, null, null, null, null, null, null, automaticResolutionRate, recontactRate,
                new AiUsage(AiUsage.Status.NOT_AGGREGATED, null, null), aiResponse, toRecontact(recontact), toAutomaticResolution(automaticResolution));
        }

        var counts = snapshot.counts();
        return new Day(date, snapshot.asOf(), counts.receivedCount(), counts.handoffRequestedCount(),
            counts.handoffRate(), counts.terminalCount(), counts.resolvedCount(), counts.closedCount(),
            counts.unconfirmedAiClosureCandidateCount(), null, null, automaticResolutionRate, recontactRate, toAiUsage(aiUsage), aiResponse,
            toRecontact(recontact), toAutomaticResolution(automaticResolution));
    }

    private Recontact toRecontact(ConversationRecontact recontact) {
        var status = Recontact.Status.valueOf(recontact.status().name());
        var counts = recontact.counts();
        if (counts == null) {
            return new Recontact(status, recontact.observationDays(), null, null, null, null);
        }
        return new Recontact(status, recontact.observationDays(), counts.eligibleTerminalCount(), counts.recontactedCount(),
            counts.excludedGuestTerminalCount(), recontact.rate());
    }

    private AutomaticResolution toAutomaticResolution(ConversationAutomaticResolution resolution) {
        var status = AutomaticResolution.Status.valueOf(resolution.status().name());
        var counts = resolution.counts();
        if (counts == null) {
            return new AutomaticResolution(status, resolution.observationDays(), null, null, null);
        }
        return new AutomaticResolution(status, resolution.observationDays(), counts.maturedTerminalCount(), counts.confirmedResolutionCount(),
            resolution.rate());
    }

    private AiResponse toAiResponse(ConversationAiResponse response) {
        var status = AiResponse.Status.valueOf(response.status().name());
        var outcomes = response.outcomes();
        if (outcomes == null) {
            return new AiResponse(status, null, null, null, null, null, null, null, null);
        }
        return new AiResponse(status, outcomes.failureCount(), outcomes.eligibleCallCount(), outcomes.failureRate(), outcomes.pendingCount(),
            outcomes.notSentCount(), outcomes.abandonedCount(), outcomes.provisional(), response.observedAt());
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
