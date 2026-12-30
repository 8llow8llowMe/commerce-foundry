package com.commercefoundry.domainlayer.adminaudit.application.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 감사 행위와 그 대상 종류(감사 줄의 {@code target=<종류>:<아이디>}). */
@Getter
@RequiredArgsConstructor
public enum SupportAdminAuditAction {
    KNOWLEDGE_CREATE("knowledge"),
    KNOWLEDGE_EDIT("knowledge"),
    KNOWLEDGE_DRAFT_CREATE("knowledge"),
    KNOWLEDGE_APPROVE("knowledge"),
    KNOWLEDGE_PUBLISH("knowledge"),
    KNOWLEDGE_ARCHIVE("knowledge"),
    CONVERSATION_ASSIGN("conversation"),
    CONVERSATION_STATUS_CHANGE("conversation"),
    CONVERSATION_MESSAGE_SEND("conversation"),
    // 대화별 보존 보류 · 해제(#470) — 사유는 싣지 않는다(보류 행에 남는다)
    CONVERSATION_RETENTION_HOLD_PLACE("conversation"),
    CONVERSATION_RETENTION_HOLD_RELEASE("conversation"),
    // AI 답변 피드백 등록(#472) — 대상은 피드백이 아니라 대화다. 사유 · 메모는 싣지 않는다
    CS_MESSAGE_FEEDBACK_CREATE("conversation");

    private final String targetType;
}
