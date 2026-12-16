package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MessageRepositoryPort {
    Optional<Message> findByConversationIdAndClientMessageId(long conversationId, String clientMessageId);
    Optional<Message> findByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);
    Optional<Message> findByConversationIdAndSourceCustomerMessageId(long conversationId, long sourceCustomerMessageId);
    boolean existsByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);

    /** 아이디 묶음 중 그 작성자 유형인 메시지를 한 번에 읽는다(in 절 — 루프 단건 조회 대신). 없는 아이디는 결과에서 빠지고 순서는 정하지 않는다. */
    List<Message> findByIdsAndAuthorType(Collection<Long> ids, MessageAuthorType authorType);

    /** 고객과 상담원 메시지에 더해 회원 이력에서만 전용 배송 답변을 읽을 수 있다. */
    List<Message> findByConversationIdAndSequenceRange(long conversationId, long afterSeq, long lastSeq, boolean includeShipmentAnswers, int limit);
    Message insertAndFlush(Message message);
}
