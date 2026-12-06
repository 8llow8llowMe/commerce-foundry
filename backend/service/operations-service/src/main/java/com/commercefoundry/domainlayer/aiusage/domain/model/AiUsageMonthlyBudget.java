package com.commercefoundry.domainlayer.aiusage.domain.model;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.YearMonth;

/**
 * 조회한 월의 전체 AI 예산 카운터. 금액은 micro-USD다.
 *
 * @param settledMicros 확정 정산액 누계
 * @param limitMicrosSnapshot 해당 월 행에 저장된 한도
 * @param reservedMicros 한도 판정 누계. 확정 정산액과 진행 중 예약의 추정액을 포함한다
 */
public record AiUsageMonthlyBudget(YearMonth period, long settledMicros, long limitMicrosSnapshot, long reservedMicros) {

    public String costCurrency() {
        return AiCost.CURRENCY;
    }

    /** 확정 정산액을 저장 한도로 나눈 비율. 1은 100%이며, 한도가 0이면 미산출이다. */
    public BigDecimal settledUsageRatio() {
        if (limitMicrosSnapshot == 0) {
            return null;
        }
        return BigDecimal.valueOf(settledMicros).divide(BigDecimal.valueOf(limitMicrosSnapshot), MathContext.DECIMAL128);
    }
}
