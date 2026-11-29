package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.persistence.dto.PageResponse;

public interface ConversationAdminUseCase {
    /** status 가 null 이면 상담원 대기(WAITING_AGENT). mine 이면 actor 가 담당인 대화만. */
    PageResponse<ConversationAdminResponses.Summary> list(ConversationStatus status, boolean mine, long actor, int page, int size);
    ConversationAdminResponses.Detail get(long conversationId);
    ConversationAdminResponses.Detail assign(long conversationId, long actor);
    ConversationAdminResponses.Detail changeStatus(long conversationId, ConversationStatus target, long actor);
}
