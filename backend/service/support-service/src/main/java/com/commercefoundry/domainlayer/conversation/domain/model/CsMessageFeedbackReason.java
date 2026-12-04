package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 운영자가 상담 AI 답변을 분류하는 피드백 사유. 어드민 응답에는 {@code {code, name, description}} 으로 내린다. */
@Getter
@RequiredArgsConstructor
public enum CsMessageFeedbackReason implements CodeNameDescribable {
    WRONG_ANSWER("잘못된 답변", "AI 답변의 내용이 사실이나 안내해야 할 정보와 다릅니다."),
    NO_EVIDENCE("근거 없음", "AI 답변을 뒷받침하는 근거 문서가 없거나 근거와 맞지 않습니다."),
    POLICY_VIOLATION("정책 위반", "AI 답변이 상담 운영 정책이나 응대 기준을 어겼습니다.");

    private final String displayName;
    private final String description;
}
