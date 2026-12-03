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

    /** #222 공개 전에는 고객과 상담원 메시지만 순번 범위에서 조회한다. */
    List<Message> findByConversationIdAndSequenceRange(long conversationId, long afterSeq, long lastSeq, int limit);
    Message insertAndFlush(Message message);
}
