package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Objects;

/** 신뢰된 운영자 경로가 마스킹한 메모를 함께 저장할 상담 AI 메시지 피드백. */
public record CsMessageFeedback(long id, long conversationId, long messageId, long reviewerMemberId, Reason reason, String maskedMemo) {

    public enum Reason {
        WRONG_ANSWER,
        NO_EVIDENCE,
        POLICY_VIOLATION
    }

    public CsMessageFeedback {
        Objects.requireNonNull(reason, "reason");
        if (id <= 0 || conversationId <= 0 || messageId <= 0 || reviewerMemberId <= 0) {
            throw new IllegalArgumentException("Invalid conversation feedback identity");
        }
        if (maskedMemo != null && (maskedMemo.isBlank() || maskedMemo.length() > 500 || maskedMemo.indexOf('\u0000') >= 0)) {
            throw new IllegalArgumentException("Invalid conversation feedback memo");
        }
    }

    @Override
    public String toString() {
        return "CsMessageFeedback[id=" + id + ", conversationId=" + conversationId + ", messageId=" + messageId + ", reason=" + reason + "]";
    }
}
