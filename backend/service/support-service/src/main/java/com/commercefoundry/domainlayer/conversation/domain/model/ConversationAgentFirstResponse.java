package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigInteger;

/** 접수 코호트의 첫 상담원 답변 관측과 측정 가능한 경과의 정확한 합계. */
public record ConversationAgentFirstResponse(long measuredCount, long unansweredCount, long inconsistentTimestampCount,
                                             BigInteger totalResponseMicros) {
    public long receivedCount() {
        return observedReplyCount() + unansweredCount;
    }

    public long observedReplyCount() {
        return measuredCount + inconsistentTimestampCount;
    }
}
