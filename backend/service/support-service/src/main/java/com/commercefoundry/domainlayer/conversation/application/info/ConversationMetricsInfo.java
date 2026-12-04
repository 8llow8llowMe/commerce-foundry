package com.commercefoundry.domainlayer.conversation.application.info;

/**
 * 상담 이벤트로 관측 가능한 집계. 미확인 건수는 저장된 AI 답변이 있고
 * 관측 기준 시각 전에 상담원 답변이 없고 RESOLVED로 끝난 후보에 한정된다.
 */
public record ConversationMetricsInfo(
    long receivedCount,
    long handoffRequestedCount,
    long resolvedCount,
    long closedCount,
    long unconfirmedAiClosureCandidateCount
) {
    public long terminalCount() {
        return resolvedCount + closedCount;
    }
}
