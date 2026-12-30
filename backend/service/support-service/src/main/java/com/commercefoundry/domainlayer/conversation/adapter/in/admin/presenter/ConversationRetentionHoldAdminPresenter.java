package com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationRetentionHoldAdminResponses.Hold;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationRetentionHoldAdminResponses.Holds;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationRetentionHoldAdminResponses.Release;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionHoldsInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import org.springframework.stereotype.Component;

@Component
public class ConversationRetentionHoldAdminPresenter {

    public Holds toHolds(ConversationRetentionHoldsInfo info) {
        return new Holds(Long.toString(info.conversationId()), info.contentErased(), info.activeHold().map(ConversationRetentionHoldAdminPresenter::toHold).orElse(null),
            info.holds().stream().map(ConversationRetentionHoldAdminPresenter::toHold).toList());
    }

    private static Hold toHold(ConversationRetentionHold hold) {
        return new Hold(Long.toString(hold.id()), hold.reason().toMetadata(), Long.toString(hold.placedByMemberId()), hold.placedAt(), toRelease(hold.release()));
    }

    private static Release toRelease(ConversationRetentionHold.Release release) {
        return release == null ? null : new Release(release.reason().toMetadata(), Long.toString(release.releasedByMemberId()), release.releasedAt());
    }
}
