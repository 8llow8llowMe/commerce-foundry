package com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationAdminDetailInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationAdminSummaryInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessagePageInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.persistence.dto.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
public class ConversationAdminPresenter {

    public PageResponse<ConversationAdminResponses.Summary> toPage(Page<ConversationAdminSummaryInfo> infos) {
        return PageResponse.of(infos.map(this::toSummary));
    }

    public ConversationAdminResponses.Detail toDetail(ConversationAdminDetailInfo info) {
        return new ConversationAdminResponses.Detail(toSummary(info.conversation()), info.events().stream().map(this::toEvent).toList(),
            info.previousConversation() == null ? null : toSummary(info.previousConversation()));
    }

    public ConversationAdminResponses.Message toMessage(MessageInfo info) {
        return new ConversationAdminResponses.Message(Long.toString(info.id()), info.seq(), info.authorType().toMetadata(), info.content());
    }

    public ConversationAdminResponses.MessagePage toMessagePage(MessagePageInfo info) {
        return new ConversationAdminResponses.MessagePage(info.messages().stream().map(this::toMessage).toList(), info.hasNext(), info.nextCursor(),
            info.lastSeq());
    }

    private ConversationAdminResponses.Summary toSummary(ConversationAdminSummaryInfo info) {
        return new ConversationAdminResponses.Summary(Long.toString(info.id()), info.status().toMetadata(), info.locale().toMetadata(),
            (info.guest() ? ConversationActorType.GUEST : ConversationActorType.CUSTOMER).toMetadata(), id(info.memberId()),
            id(info.assigneeMemberId()), metadata(info.handoffReason()), info.handoffRequestedAt(), info.lastSeq(),
            metadata(info.category()), metadata(info.urgency()));
    }

    private ConversationAdminResponses.Event toEvent(ConversationAdminDetailInfo.Event event) {
        return new ConversationAdminResponses.Event(event.kind().toMetadata(), event.fromStatus().toMetadata(), event.toStatus().toMetadata(),
            event.actorType().toMetadata(), id(event.actorMemberId()), id(event.assigneeMemberId()), metadata(event.reason()),
            metadata(event.reasonDetail()), event.occurredAt());
    }

    private static String id(Long value) {
        return value == null ? null : Long.toString(value);
    }

    private static CodeNameDescriptionMetadata metadata(CodeNameDescribable value) {
        return value == null ? null : value.toMetadata();
    }
}
