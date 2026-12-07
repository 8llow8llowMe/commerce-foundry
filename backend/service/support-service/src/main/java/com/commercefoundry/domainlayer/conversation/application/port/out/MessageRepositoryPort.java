package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import java.util.List;
import java.util.Optional;

public interface MessageRepositoryPort {
    Optional<Message> findByConversationIdAndClientMessageId(long conversationId, String clientMessageId);
    Optional<Message> findByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);
    Optional<Message> findByConversationIdAndSourceCustomerMessageId(long conversationId, long sourceCustomerMessageId);
    boolean existsByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);

    /** 고객과 상담원 메시지에 더해 회원 이력에서만 전용 배송 답변을 읽을 수 있다. */
    List<Message> findByConversationIdAndSequenceRange(long conversationId, long afterSeq, long lastSeq, boolean includeShipmentAnswers, int limit);
    Message insertAndFlush(Message message);
}
