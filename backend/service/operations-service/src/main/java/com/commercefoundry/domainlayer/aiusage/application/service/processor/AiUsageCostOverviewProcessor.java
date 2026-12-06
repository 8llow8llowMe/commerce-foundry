package com.commercefoundry.domainlayer.aiusage.application.service.processor;

import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDailyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageMonthlyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.DailyCost;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.ModelCost;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCostOverview.SupportFaqCosts;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AiUsageCostOverviewProcessor {

    private final AiUsageDailyCostQueryPort dailyCost;
    private final AiUsageMonthlyCostQueryPort monthlyCost;
    private final AiUsageMonthlyBudgetReadProcessor monthlyBudget;

    /**
     * 호출자의 격리 수준과 관계없이 세 조회를 하나의 DB 스냅숏에서 읽는다.
     * 상담 비용은 costAsOf를 적용하며, 전체 예산은 이 읽기 스냅숏에 보이는 현재 월 카운터다.
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.REPEATABLE_READ)
    public AiUsageCostOverview readSupportFaq(LocalDate dailyFrom, LocalDate dailyTo, YearMonth reservationMonth, Instant costAsOf) {
        var daily = dailyCost.readSupportFaq(dailyFrom, dailyTo, costAsOf).stream()
            .map(group -> new DailyCost(group.calledDate(), new ModelCost(
                group.feature(), group.provider(), group.model(), group.costCurrency(), group.measuredTokens(),
                group.settledCostMicros(), group.measuredCostMicros(), group.estimatedSettledCostMicros(), group.pendingEstimateMicros()
            )))
            .toList();
        var monthly = monthlyCost.readSupportFaq(reservationMonth, costAsOf).stream()
            .map(group -> new ModelCost(
                group.feature(), group.provider(), group.model(), group.costCurrency(), group.measuredTokens(),
                group.settledCostMicros(), group.measuredCostMicros(), group.estimatedSettledCostMicros(), group.pendingEstimateMicros()
            ))
            .toList();
        var costs = new SupportFaqCosts(dailyFrom, dailyTo, reservationMonth, costAsOf, daily, monthly);
        return new AiUsageCostOverview(costs, monthlyBudget.read(reservationMonth));
    }
}
