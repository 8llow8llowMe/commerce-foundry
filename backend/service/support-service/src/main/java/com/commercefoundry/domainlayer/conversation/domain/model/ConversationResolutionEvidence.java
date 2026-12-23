package com.commercefoundry.domainlayer.conversation.domain.model;

/** 최초 종료 코호트의 저장 근거. 상담원 답변은 종료 전이 분류와 별도로 관측한다. */
public record ConversationResolutionEvidence(
    long terminalCount,
    long operatorResolvedCount,
    long terminalWithAgentMessageCount,
    long operatorClosedFromHumanActiveCount,
    long operatorClosedFromWaitingAgentCount,
    long customerConfirmedCount
) {

    /** 관측된 최초 종료 중 운영자의 해결 전이도 고객의 해결 확인도 없는 건수다. */
    public long terminalWithoutRecordedResolutionCount() {
        return terminalCount - operatorResolvedCount - customerConfirmedCount;
    }

    /** 현재 운영자 종료 전이 분류에 해당하지 않는 최초 종료 건수다. 고객 해결 확인도 포함한다. */
    public long terminalWithoutRecognizedOperatorTransitionCount() {
        return terminalCount - operatorResolvedCount - operatorClosedFromHumanActiveCount - operatorClosedFromWaitingAgentCount;
    }
}
