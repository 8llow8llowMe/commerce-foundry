package com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationHandoffObservationInternalResponse;
import com.commercefoundry.domainlayer.conversation.application.info.HandoffObservationInfo;
import org.springframework.stereotype.Component;

@Component
public class ConversationHandoffObservationInternalPresenter {

    public ConversationHandoffObservationInternalResponse toResponse(HandoffObservationInfo info) {
        var items = info.items().stream()
            .map(item -> new ConversationHandoffObservationInternalResponse.Item(Long.toString(item.conversationId()), item.handoffRequestedAt(),
                item.waitingSince()))
            .toList();
        return new ConversationHandoffObservationInternalResponse(info.observedAt(), info.businessHours().toMetadata(), items, info.hasMore());
    }
}
