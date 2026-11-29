package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.presenter.ConversationWebPresenter;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class ConversationWebFacade implements ConversationWebUseCase {
    private final ConversationProcessor conversations;
    private final ConversationMessageProcessor messages;
    private final ConversationHandoffProcessor handoffs;
    private final GuestSessionProcessor guests;
    private final ConversationWebPresenter presenter;
    private final ConversationStreamProcessor streams;

    // 비회원은 자격 행을 잠그고 열린 대화를 찾으므로 같은 세션의 동시 요청은 줄을 선다. 회원은 잠글 행이 없어 유니크가 패자를 409 SUPPORT_016 으로 막는다
    @Override
    public ConversationWebResponses.Detail open(Long memberId, String guestToken, ConversationOpenCommand command) {
        return presenter.detail(memberId != null ? conversations.openForMember(memberId, command.locale())
            : conversations.openForGuest(guests.resolveForUpdate(guestToken), command.locale()));
    }

    // Guest reads require a write transaction: credential locks survive through ownership and message reads.
    @Override
    public ConversationWebResponses.Detail get(long conversationId, Long memberId, String guestToken) {
        return presenter.detail(memberId != null ? conversations.getForMember(conversationId, memberId)
            : conversations.getForGuest(conversationId, guests.resolveForUpdate(guestToken)));
    }

    @Override
    public ConversationWebResponses.MessagePage messages(long conversationId, Long memberId, String guestToken, long cursor, int size) {
        return presenter.page(memberId != null ? messages.getForMember(conversationId, memberId, cursor, size)
            : messages.getForGuest(conversationId, guests.resolveForUpdate(guestToken), cursor, size));
    }

    // 실시간 연결(#470 PR-1a)에는 커밋 뒤에만 나간다 — 롤백되면 나가지 않는다. 같은 키 재생도 같은 순번이라 받는 쪽이 거른다
    @Override
    public ConversationWebResponses.Message append(long conversationId, Long memberId, String guestToken, String key, String content) {
        MessageInfo message = memberId != null ? messages.appendForMember(conversationId, memberId, key, content)
            : messages.appendForGuest(conversationId, guests.resolveForUpdate(guestToken), key, content);
        streams.publishAfterCommit(ConversationStreamProcessor.messageCreated(message));
        return presenter.message(message);
    }

    // 잠금 순서는 메시지 쓰기와 같다: 비회원 자격 → 대화 행. 전이 저장과 전이 기록은 이 트랜잭션 하나로 함께 커밋 · 롤백된다.
    // 상태 이벤트는 이관 outbox 와 같은 트랜잭션 경계 — 커밋 뒤에만 나간다
    @Override
    public ConversationWebResponses.Detail requestHandoff(long conversationId, Long memberId, String guestToken) {
        ConversationInfo conversation = memberId != null ? handoffs.requestForMember(conversationId, memberId)
            : handoffs.requestForGuest(conversationId, guests.resolveForUpdate(guestToken));
        streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(conversation));
        return presenter.detail(conversation);
    }

    @Override
    public ConversationWebResponses.Detail cancelHandoff(long conversationId, Long memberId, String guestToken) {
        ConversationInfo conversation = memberId != null ? handoffs.cancelForMember(conversationId, memberId)
            : handoffs.cancelForGuest(conversationId, guests.resolveForUpdate(guestToken));
        streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(conversation));
        return presenter.detail(conversation);
    }
}
