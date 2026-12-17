package com.commercefoundry.domainlayer.conversation.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationStreamSnapshotInfo;
import com.commercefoundry.domainlayer.conversation.application.info.FaqAnswerInfo;
import com.commercefoundry.domainlayer.conversation.application.info.FaqTurnResult;
import com.commercefoundry.domainlayer.conversation.application.info.HandoffNoticeInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessagePageInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
public class ConversationWebPresenter {
    public ConversationWebResponses.Detail detail(ConversationInfo info) {
        return detail(info, null);
    }

    /** 상담원 대기 안내(#471)가 있으면 대화 언어로 싣는다. {@code notice} 가 null 이면 안내 키 없이 기존 모양 그대로다. */
    public ConversationWebResponses.Detail detail(ConversationInfo info, HandoffNoticeInfo notice) {
        return new ConversationWebResponses.Detail(String.valueOf(info.id()), info.locale().name(), info.channel().name(), info.status().name(), info.lastSeq(),
            notice == null ? null : handoffNotice(notice, info.locale()));
    }

    private ConversationWebResponses.HandoffNotice handoffNotice(HandoffNoticeInfo notice, ConversationLocale locale) {
        Locale language = locale == ConversationLocale.EN ? Locale.ENGLISH : Locale.KOREAN;
        return new ConversationWebResponses.HandoffNotice(notice.code().toMetadata(language), notice.nextOpenAt(), notice.closesAt(), notice.expectedResponseMinutes());
    }

    public ConversationWebResponses.Message message(MessageInfo info) {
        return new ConversationWebResponses.Message(String.valueOf(info.id()), String.valueOf(info.conversationId()), info.seq(),
            info.authorType().name(), info.status().name(), info.content());
    }

    public ConversationWebResponses.AppendedMessage appendedMessage(MessageInfo info, FaqTurnResult result) {
        ConversationWebResponses.Message message = message(info);
        FaqAnswerInfo faq = result.answer();
        ConversationWebResponses.FaqAnswer answer = faq == null ? null : new ConversationWebResponses.FaqAnswer(
            String.valueOf(faq.id()), faq.seq(), String.valueOf(faq.sourceCustomerMessageId()), faq.content(), String.valueOf(faq.documentId()), faq.revisionNumber());
        return new ConversationWebResponses.AppendedMessage(message.id(), message.conversationId(), message.seq(), message.authorType(), message.status(),
            message.content(), answer, result.notice());
    }

    public ConversationWebResponses.StreamSnapshot snapshot(ConversationStreamSnapshotInfo info, HandoffNoticeInfo notice) {
        return new ConversationWebResponses.StreamSnapshot(detail(info.conversation(), notice), info.messages().stream().map(this::message).toList(), info.truncated());
    }

    public ConversationWebResponses.MessagePage page(MessagePageInfo info) {
        return new ConversationWebResponses.MessagePage(info.messages().stream().map(this::message).toList(), info.hasNext(), info.nextCursor(), info.lastSeq());
    }
}
