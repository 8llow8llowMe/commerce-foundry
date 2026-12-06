package com.commercefoundry.domainlayer.aiusage.application.port.out.query;

import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import java.time.LocalDate;

/**
 * 보존된 원장의 호출일·기능·공급자·모델·통화별 집계. 공급자 null은 미기록이다.
 * 금액은 micro-USD이며, 해당 분류에 원천 행이 없으면 null이다.
 *
 * @param measuredTokens 실측 사용량이 있는 정산 행의 토큰 합. 실측 행이 없으면 null
 * @param settledCostMicros 닫힌 행의 원장 정산액 합. 실측분·추정분·비용 0인 종료를 포함한다
 * @param measuredCostMicros COMPLETED·UNUSABLE의 정산액 합
 * @param estimatedSettledCostMicros TIMEOUT·ABANDONED의 추정 정산액 합
 * @param pendingEstimateMicros 관측 시점에 미정산인 행의 예약액 합
 */
public record AiUsageDailyCostQueryResult(
    LocalDate calledDate,
    String feature,
    String provider,
    String model,
    String costCurrency,
    AiTokenUsage measuredTokens,
    Long settledCostMicros,
    Long measuredCostMicros,
    Long estimatedSettledCostMicros,
    Long pendingEstimateMicros
) {
}
