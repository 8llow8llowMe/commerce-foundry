package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 고객 응답은 코드만(제어 코드 예외), 어드민 응답은 {@code {code, name, description}} 으로 내린다. */
@Getter
@RequiredArgsConstructor
public enum ConversationStatus implements CodeNameDescribable {
    AI_ACTIVE("AI 상담 중", "AI 가 답하고 있는 대화입니다."),
    WAITING_AGENT("상담원 대기", "고객이 상담원 연결을 기다리고 있습니다."),
    HUMAN_ACTIVE("상담원 상담 중", "담당 상담원이 응대하고 있습니다."),
    RESOLVED("해결", "상담원이 해결로 마쳤거나 고객이 해결을 확인한 대화입니다."),
    CLOSED("종료", "더 이상 진행하지 않는 대화입니다.");

    private final String displayName;
    private final String description;

    /** 해결 · 종료 전의 열린 대화인지 — 소유자(회원 · 비회원 세션)당 열린 대화는 하나다 (#470 B2b-2). */
    public boolean isOpen() {
        return this != RESOLVED && this != CLOSED;
    }
}
