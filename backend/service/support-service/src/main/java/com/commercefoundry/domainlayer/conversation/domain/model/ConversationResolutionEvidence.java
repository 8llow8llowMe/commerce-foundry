package com.commercefoundry.domainlayer.conversation.domain.model;

/** 최초 종료 코호트의 저장 근거. 운영자 해결과 상담원 답변의 관측 건수는 겹칠 수 있다. */
public record ConversationResolutionEvidence(long terminalCount, long operatorResolvedCount, long terminalWithAgentMessageCount) {

    /** 관측된 최초 종료 중 운영자가 해결로 전이한 기록이 없는 건수다. */
    public long terminalWithoutRecordedResolutionCount() {
        return terminalCount - operatorResolvedCount;
    }
}
