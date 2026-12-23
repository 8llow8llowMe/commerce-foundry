package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 상담 이벤트로 관측 가능한 집계. 미확인 건수는 저장된 AI 답변이 있고
 * 관측 기준 시각 전에 상담원 답변이 없으며, 고객 확인 없이 RESOLVED로 끝난 후보에 한정된다.
 */
public record ConversationMetricsCounts(
    long receivedCount,
    long handoffRequestedCount,
    long resolvedCount,
    long closedCount,
    long unconfirmedAiClosureCandidateCount
) {
    public BigDecimal handoffRate() {
        return receivedCount == 0 ? null : BigDecimal.valueOf(handoffRequestedCount)
            .divide(BigDecimal.valueOf(receivedCount), 4, RoundingMode.HALF_UP);
    }

    public long terminalCount() {
        return resolvedCount + closedCount;
    }
}
