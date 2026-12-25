package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.custom;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface ConversationQueueCustomRepository {
    /** 상태 밖의 조건은 null 이면 적용하지 않는다. 정렬은 항상 이관 요청 오래된 순 · 아이디 순이다. */
    Page<ConversationEntity> findFilteredAdminPage(ConversationStatus status, Long assigneeMemberId, HandoffRequestedWindow window,
                                                   InquiryCategory category, InquiryUrgency urgency, Pageable pageable);
}
