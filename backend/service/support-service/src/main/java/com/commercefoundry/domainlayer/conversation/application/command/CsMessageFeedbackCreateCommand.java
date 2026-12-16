package com.commercefoundry.domainlayer.conversation.application.command;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import java.util.Objects;

/**
 * 운영자 AI 답변 피드백 등록 입력(#472). {@code rawMemo} 는 마스킹 전 요청 원문이라 {@link #toString()} 에 넣지 않는다 — 로그 · 예외 메시지로 새지 않게.
 * 작성자 {@code reviewerMemberId} 는 토큰의 회원 아이디만 넣는다(요청 본문 값이 아니다).
 */
public record CsMessageFeedbackCreateCommand(long conversationId, long messageId, long reviewerMemberId, CsMessageFeedbackReason reason, String rawMemo) {

    public CsMessageFeedbackCreateCommand {
        Objects.requireNonNull(reason, "reason");
    }

    @Override
    public String toString() {
        return "CsMessageFeedbackCreateCommand[conversationId=" + conversationId + ", messageId=" + messageId + ", reviewerMemberId=" + reviewerMemberId
            + ", reason=" + reason + ", memoPresent=" + (rawMemo != null) + "]";
    }
}
