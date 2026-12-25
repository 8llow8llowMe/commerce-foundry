package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessagePageInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class ConversationMessageInternalFacade implements ConversationMessageInternalUseCase {
    private final ConversationMessageProcessor messages;
    private final GuestSessionProcessor guests;

    @Override
    @Transactional(readOnly = true)
    public MessagePageInfo getForMember(long conversationId, long memberId, long afterSeq, int size) {
        return messages.getForMember(conversationId, memberId, afterSeq, size);
    }

    @Override
    public MessagePageInfo getForGuest(long conversationId, String token, long afterSeq, int size) {
        return messages.getForGuest(conversationId, guests.resolveForUpdate(token), afterSeq, size);
    }

    /**
     * 서비스 간 고객 메시지 쓰기. 마스킹 전 원문의 민감 정보 판정({@code MessageAppendInfo#sensitiveContent}, #471)은 대화 긴급도에만 반영하고(#222)
     * 여기서 더 쓰지 않는다 — 이 경로는 AI_DECISION 이관 · 자동 답변 차단을 하지 않는다. 이 경로로 받은 고객 메시지에 자동 답변을 이어 붙이려면 웹 경로({@code ConversationWebFacade})처럼
     * 같은 트랜잭션에서 {@code ConversationHandoffProcessor#requestForInquiry} 로 이관 처리를 먼저 거쳐야 한다.
     */
    @Override
    public MessageInfo appendForMember(long conversationId, long memberId, String clientMessageId, String rawContent) {
        return messages.appendForMember(conversationId, memberId, clientMessageId, rawContent);
    }

    /** {@link #appendForMember} 와 같다 — 민감 정보 판정을 이관에 쓰지 않으므로 자동 답변을 붙이려면 이관 처리를 먼저 거쳐야 한다(#471). */
    @Override
    public MessageInfo appendForGuest(long conversationId, String token, String clientMessageId, String rawContent) {
        return messages.appendForGuest(conversationId, guests.resolveForUpdate(token), clientMessageId, rawContent);
    }
}
