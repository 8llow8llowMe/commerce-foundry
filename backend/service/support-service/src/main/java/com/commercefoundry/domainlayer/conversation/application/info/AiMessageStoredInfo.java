package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.Message;

/** 서버 내부의 AI 메시지 저장 영수증. 작성자나 메시지 본문을 반환하지 않는다. */
public record AiMessageStoredInfo(long id, long conversationId, long seq) {
    public static AiMessageStoredInfo from(Message message) {
        return new AiMessageStoredInfo(message.id(), message.conversationId(), message.seq());
    }
}
