package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Objects;

/**
 * 신뢰된 운영자 경로가 마스킹한 메모를 함께 저장할 상담 AI 메시지 피드백.
 *
 * <p>메모 500자 상한은 <b>마스킹 · 정규화 뒤 저장 값</b> 기준이다(DB 칸 길이와 같다). 요청 원문 길이 검사는 이 모델의 몫이 아니다 —
 * 등록 경로의 정책이 마스킹 뒤 길이를 다시 재 넘치면 400 으로 돌려보내고, 이 생성자는 저장할 수 없는 값을 막는 마지막 경계다.
 */
public record CsMessageFeedback(long id, long conversationId, long messageId, long reviewerMemberId, CsMessageFeedbackReason reason, String maskedMemo) {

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
