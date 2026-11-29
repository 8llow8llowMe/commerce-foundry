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
    CONVERSATION_MESSAGE_SEND("conversation");

    private final String targetType;
}
