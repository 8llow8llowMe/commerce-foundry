package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;

/** In-process foundation; member identifiers must come from a trusted authentication boundary. */
public interface ConversationInternalUseCase {
    /** 새 대화를 만든다. 같은 소유자의 열린 대화가 이미 있으면 SUPPORT_016 이다(소유자당 열린 대화 1개, #470 B2b-2). */
    ConversationInfo createForMember(long memberId, ConversationLocale locale);
    ConversationInfo createForGuest(String token, ConversationLocale locale);
    /** 열린 대화 가져오기 또는 만들기 — 고객 상담 열기와 같은 규칙이다. */
    ConversationInfo openForMember(long memberId, ConversationLocale locale);
    ConversationInfo openForGuest(String token, ConversationLocale locale);
    ConversationInfo getForMember(long conversationId, long memberId);
    ConversationInfo getForGuest(long conversationId, String token);
}
