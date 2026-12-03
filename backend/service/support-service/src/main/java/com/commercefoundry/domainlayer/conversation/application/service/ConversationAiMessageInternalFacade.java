package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.info.AiMessageStoredInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAiMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** AI 응답의 저장만 담당한다. 실시간 게시와 고객 공개는 #222에서 연동한다. */
@Service
@RequiredArgsConstructor
@Transactional
public class ConversationAiMessageInternalFacade implements ConversationAiMessageInternalUseCase {
    private final ConversationMessageProcessor messages;
    private final GuestSessionProcessor guests;

    @Override
    public AiMessageStoredInfo appendAiForMember(long conversationId, long memberId, long sourceCustomerMessageId, String rawContent) {
        return messages.appendAiForMember(conversationId, memberId, sourceCustomerMessageId, rawContent);
    }

    @Override
    public AiMessageStoredInfo appendAiForGuest(long conversationId, String token, long sourceCustomerMessageId, String rawContent) {
        return messages.appendAiForGuest(conversationId, guests.resolveForUpdate(token), sourceCustomerMessageId, rawContent);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isAiMessageInConversation(long conversationId, long messageId) {
        return messages.isAiMessageInConversation(conversationId, messageId);
    }
}
