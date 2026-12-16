package com.commercefoundry.domainlayer.conversation.application.info;

/**
 * 어드민 개선 목록 한 건(#472) — 피드백과 그 AI 메시지의 저장 본문. 본문은 저장 때 이미 개인정보를 가린 값이고, 메시지를 더 읽을 수 없으면 null 이다.
 * 메모 · 본문은 {@link #toString()} 에 넣지 않는다.
 */
public record CsMessageFeedbackAdminItemInfo(CsMessageFeedbackImprovementInfo feedback, String messageContent) {

    @Override
    public String toString() {
        return "CsMessageFeedbackAdminItemInfo[feedback=" + feedback + ", messageContentPresent=" + (messageContent != null) + "]";
    }
}
