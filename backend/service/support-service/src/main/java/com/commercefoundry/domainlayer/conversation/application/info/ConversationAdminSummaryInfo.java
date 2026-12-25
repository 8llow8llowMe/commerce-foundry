package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import java.time.Instant;

/** 어드민 상담 큐 · 상세의 대화 요약. 메시지 본문 · 비회원 세션 아이디는 담지 않는다. */
public record ConversationAdminSummaryInfo(long id, ConversationStatus status, ConversationLocale locale, Long memberId, boolean guest,
                                           Long assigneeMemberId, HandoffReason handoffReason, Instant handoffRequestedAt, long lastSeq,
                                           InquiryCategory category, InquiryUrgency urgency) {
    public static ConversationAdminSummaryInfo from(Conversation conversation) {
        return new ConversationAdminSummaryInfo(conversation.id(), conversation.status(), conversation.locale(), conversation.memberId(),
            conversation.guestSessionId() != null, conversation.assigneeMemberId(), conversation.handoffReason(), conversation.handoffRequestedAt(),
            conversation.lastSeq(), conversation.inquiryCategory(), conversation.inquiryUrgency());
    }
}
