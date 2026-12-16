package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MessageRepository extends JpaRepository<MessageEntity, Long> {
    @Query("""
        select m from MessageEntity m
        where m.conversationId = :conversationId and m.seq > :afterSeq and m.seq <= :lastSeq
          and (m.authorType in (com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.CUSTOMER,
                                com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.AGENT)
               or (:includeShipmentAnswers = true and m.shipmentAnswer = true))
        order by m.seq asc
        """)
    List<MessageEntity> findByConversationIdAndSequenceRange(long conversationId, long afterSeq, long lastSeq,
                                                            boolean includeShipmentAnswers, Pageable pageable);
    // 어드민 AI 답변 읽기(#472) — uk_support_message_conversation_id_seq 의 (conversation_id, seq) 범위를 타고 작성자 유형은 행에서 거른다
    @Query("""
        select m from MessageEntity m
        where m.conversationId = :conversationId and m.authorType = :authorType and m.seq > :afterSeq and m.seq <= :lastSeq
        order by m.seq asc
        """)
    List<MessageEntity> findByConversationIdAndAuthorTypeInSequenceRange(long conversationId, MessageAuthorType authorType, long afterSeq, long lastSeq,
                                                                         Limit limit);
    Optional<MessageEntity> findByConversationIdAndClientMessageId(long conversationId, String clientMessageId);
    Optional<MessageEntity> findByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);
    Optional<MessageEntity> findByConversationIdAndSourceCustomerMessageId(long conversationId, long sourceCustomerMessageId);
    boolean existsByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);
    List<MessageEntity> findByIdInAndAuthorType(Collection<Long> ids, MessageAuthorType authorType);
}
