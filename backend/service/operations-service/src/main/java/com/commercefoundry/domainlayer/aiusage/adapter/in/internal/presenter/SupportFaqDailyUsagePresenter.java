package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageBatchResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageBatchResponse.Day;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse.Group;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse.Tokens;
import com.commercefoundry.domainlayer.aiusage.application.info.SupportFaqDailyUsageInfo;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.DailyCost;
import org.springframework.stereotype.Component;

@Component
public class SupportFaqDailyUsagePresenter {

    public SupportFaqDailyUsageResponse toResponse(SupportFaqDailyUsageInfo usage) {
        var groups = usage.groups().stream().map(this::toGroup).toList();
        return new SupportFaqDailyUsageResponse(usage.from(), usage.to(), usage.zone().getId(), usage.asOf(), groups);
    }

    public SupportFaqDailyUsageBatchResponse toResponse(SupportFaqDailyUsageInfo.Batch usage) {
        var days = usage.cutoffs().entrySet().stream().map(day -> new Day(day.getKey(), day.getValue())).toList();
        var groups = usage.groups().stream().map(this::toGroup).toList();
        return new SupportFaqDailyUsageBatchResponse(usage.zone().getId(), days, groups);
    }

    private Group toGroup(DailyCost row) {
        var cost = row.modelCost();
        var usage = cost.measuredTokens();
        Tokens tokens = usage == null ? null : new Tokens(usage.inputTokens(), usage.outputTokens(),
            usage.cacheCreationInputTokens(), usage.cacheReadInputTokens());
        return new Group(row.calledDate(), cost.feature(), cost.provider(), cost.model(), cost.costCurrency(), tokens,
            cost.settledCostMicros(), cost.measuredCostMicros(), cost.estimatedSettledCostMicros(), cost.pendingEstimateMicros());
    }
}
