package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.CsMessageFeedbackEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CsMessageFeedbackRepository extends JpaRepository<CsMessageFeedbackEntity, Long> {

    Optional<CsMessageFeedbackEntity> findByConversationIdAndMessageIdAndReviewerMemberId(long conversationId, long messageId, long reviewerMemberId);
}
