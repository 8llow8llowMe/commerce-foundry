package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.persistence.dto.PageResponse;

public interface ConversationAdminUseCase {
    PageResponse<ConversationAdminResponses.Summary> list(ConversationAdminQuery query, long actor);
    ConversationAdminResponses.Detail get(long conversationId);
    ConversationAdminResponses.Detail assign(long conversationId, long actor);
    ConversationAdminResponses.Detail changeStatus(long conversationId, ConversationStatusChangeCommand command, long actor);
}
