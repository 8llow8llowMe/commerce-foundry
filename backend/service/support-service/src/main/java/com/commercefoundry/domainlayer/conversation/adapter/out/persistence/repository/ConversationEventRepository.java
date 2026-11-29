package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConversationEventRepository extends JpaRepository<ConversationEventEntity, Long> {
    List<ConversationEventEntity> findByConversationIdOrderByIdAsc(long conversationId);
}
