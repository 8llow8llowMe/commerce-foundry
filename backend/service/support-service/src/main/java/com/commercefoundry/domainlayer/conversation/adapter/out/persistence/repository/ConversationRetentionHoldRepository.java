package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationRetentionHoldEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConversationRetentionHoldRepository extends JpaRepository<ConversationRetentionHoldEntity, Long> {

    List<ConversationRetentionHoldEntity> findByConversationIdOrderByIdDesc(long conversationId);
}
