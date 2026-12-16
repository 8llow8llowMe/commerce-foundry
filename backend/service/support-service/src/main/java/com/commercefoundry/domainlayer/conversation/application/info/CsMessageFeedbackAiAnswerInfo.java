package com.commercefoundry.domainlayer.conversation.application.info;

import java.time.Instant;

/**
 * 어드민 AI 답변 읽기 한 건(#472) — 대화의 AI 메시지와 요청한 운영자 본인의 피드백. 본문은 저장 때 이미 개인정보를 가린 값이다.
 * {@code myFeedback} 은 그 운영자가 이 메시지에 남긴 피드백이고 없으면 null 이다(다른 운영자 것은 싣지 않는다). 본문은 {@link #toString()} 에 넣지 않는다.
 */
public record CsMessageFeedbackAiAnswerInfo(long messageId, long seq, long sourceCustomerMessageId, String content, Instant createdAt,
                                            CsMessageFeedbackImprovementInfo myFeedback) {

    @Override
    public String toString() {
        return "CsMessageFeedbackAiAnswerInfo[messageId=" + messageId + ", seq=" + seq + ", sourceCustomerMessageId=" + sourceCustomerMessageId
            + ", createdAt=" + createdAt + ", myFeedback=" + myFeedback + "]";
    }
}
