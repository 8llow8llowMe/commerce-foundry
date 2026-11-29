package com.commercefoundry.domainlayer.conversation.application.command;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import java.util.Objects;

/** 어드민 상담 해결 · 종료 요청. 바꿀 상태는 RESOLVED · CLOSED 만 온다(요청 검증). */
public record ConversationStatusChangeCommand(ConversationStatus target) {
    public ConversationStatusChangeCommand {
        Objects.requireNonNull(target);
    }
}
