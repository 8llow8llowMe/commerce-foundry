package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.custom;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface ConversationQueueCustomRepository {
    Page<ConversationEntity> findAdminPageInHandoffWindow(ConversationStatus status, Long assigneeMemberId, HandoffRequestedWindow window,
                                                         Pageable pageable);
}
