package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum ConversationEventKind implements CodeNameDescribable {
    HANDOFF_REQUESTED("상담원 연결 요청"),
    HANDOFF_CANCELLED("상담원 연결 취소"),
    ASSIGNED("상담원 배정"),
    STATUS_CHANGED("상태 변경");

    private final String displayName;
}
