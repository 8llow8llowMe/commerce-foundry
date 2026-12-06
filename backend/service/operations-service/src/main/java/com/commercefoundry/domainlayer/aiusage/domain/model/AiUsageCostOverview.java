package com.commercefoundry.domainlayer.aiusage.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

/** 상담 FAQ 원장 비용과 조회에서 보이는 전체 AI 월 예산. */
public record AiUsageCostOverview(SupportFaqCosts supportFaqCosts, Optional<AiUsageMonthlyBudget> currentOverallMonthlyBudget) {

    /** 호출일 [dailyFrom, dailyTo)와 예약 월 각각의 보존 원장 비용. asOf는 호출·정산의 제외 경계다. */
    public record SupportFaqCosts(
        LocalDate dailyFrom, LocalDate dailyTo, YearMonth reservationMonth, Instant asOf,
        List<DailyCost> dailyCosts, List<ModelCost> monthlyCosts
    ) {
        public SupportFaqCosts {
            dailyCosts = List.copyOf(dailyCosts);
            monthlyCosts = List.copyOf(monthlyCosts);
        }
    }

    public record DailyCost(LocalDate calledDate, ModelCost modelCost) {
    }

    /** 금액은 micro-USD다. null 금액·토큰은 해당 분류가 미관측임을 뜻하며, null 공급자는 미기록이다. */
    public record ModelCost(
        String feature, String provider, String model, String costCurrency, AiTokenUsage measuredTokens,
        Long settledCostMicros, Long measuredCostMicros, Long estimatedSettledCostMicros, Long pendingEstimateMicros
    ) {
    }
}
