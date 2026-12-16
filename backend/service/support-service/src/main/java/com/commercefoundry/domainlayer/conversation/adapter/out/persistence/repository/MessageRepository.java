package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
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
    Optional<MessageEntity> findByConversationIdAndClientMessageId(long conversationId, String clientMessageId);
    Optional<MessageEntity> findByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);
    Optional<MessageEntity> findByConversationIdAndSourceCustomerMessageId(long conversationId, long sourceCustomerMessageId);
    boolean existsByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);
    List<MessageEntity> findByIdInAndAuthorType(Collection<Long> ids, MessageAuthorType authorType);
}
