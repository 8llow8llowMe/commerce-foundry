package com.commercefoundry.domainlayer.conversation.domain.model;

/** 최초 종료 코호트의 저장 근거. 상담원 답변은 종료 전이 분류와 별도로 관측한다. */
public record ConversationResolutionEvidence(
    long terminalCount,
    long operatorResolvedCount,
    long terminalWithAgentMessageCount,
    long operatorClosedFromHumanActiveCount,
    long operatorClosedFromWaitingAgentCount
) {

    /** 관측된 최초 종료 중 운영자가 해결로 전이한 기록이 없는 건수다. */
    public long terminalWithoutRecordedResolutionCount() {
        return terminalCount - operatorResolvedCount;
    }

    /** 현재 운영자 종료 전이 분류에 해당하지 않는 최초 종료 건수다. */
    public long terminalWithoutRecognizedOperatorTransitionCount() {
        return terminalWithoutRecordedResolutionCount() - operatorClosedFromHumanActiveCount - operatorClosedFromWaitingAgentCount;
    }
}
