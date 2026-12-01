package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.persistence.dto.PageResponse;

public interface ConversationAdminUseCase {
    PageResponse<ConversationAdminResponses.Summary> list(ConversationAdminQuery query, long actor);
    ConversationAdminResponses.Detail get(long conversationId);
    ConversationAdminResponses.Detail assign(long conversationId, long actor);

    ConversationAdminResponses.Detail assignTo(long conversationId, long assigneeMemberId, long actor);
    ConversationAdminResponses.Detail changeStatus(long conversationId, ConversationStatusChangeCommand command, long actor);
    ConversationAdminResponses.MessagePage messages(long conversationId, long cursor, int size);
    /** 담당 상담원 메시지 저장 또는 재생. key 는 소문자 canonical UUID 멱등 키다. */
    ConversationAdminResponses.Message sendMessage(long conversationId, String key, String content, long actor);
}
