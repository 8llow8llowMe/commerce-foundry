package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import java.time.Instant;

/**
 * 피드백 등록 결과(#472). {@code created} 가 true 면 이번 요청이 행을 만들었고(201), false 면 같은 운영자 · 메시지 · 사유 · 메모의 기존 행을 돌려준 재생이다(200).
 * 작성 운영자 식별자는 싣지 않는다. 메모는 저장된(마스킹된) 값이며 {@link #toString()} 에는 넣지 않는다.
 */
public record CsMessageFeedbackRegistrationInfo(long feedbackId, long conversationId, long messageId, CsMessageFeedbackReason reason, String maskedMemo,
                                                Instant createdAt, boolean created) {

    @Override
    public String toString() {
        return "CsMessageFeedbackRegistrationInfo[feedbackId=" + feedbackId + ", conversationId=" + conversationId + ", messageId=" + messageId
            + ", reason=" + reason + ", createdAt=" + createdAt + ", created=" + created + "]";
    }
}
