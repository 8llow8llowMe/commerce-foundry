package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import java.time.Instant;

/**
 * 개선 목록에 모으는 운영자 피드백 한 건. 작성 운영자 식별자는 싣지 않는다 — 개선 목록은 답변 · 근거 · 정책을 고치는 용도이고
 * 누가 표시했는지는 감사 로그의 몫이다. 메모는 저장 시 마스킹된 값이며 {@link #toString()} 에는 넣지 않는다.
 */
public record CsMessageFeedbackImprovementInfo(long feedbackId, long conversationId, long messageId, CsMessageFeedbackReason reason,
                                               String maskedMemo, Instant createdAt) {

    @Override
    public String toString() {
        return "CsMessageFeedbackImprovementInfo[feedbackId=" + feedbackId + ", conversationId=" + conversationId + ", messageId=" + messageId
            + ", reason=" + reason + ", createdAt=" + createdAt + "]";
    }
}
