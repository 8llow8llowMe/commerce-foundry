package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.presenter.ConversationWebPresenter;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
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

    @Override
    public ConversationWebResponses.Message append(long conversationId, Long memberId, String guestToken, String key, String content) {
        return presenter.message(memberId != null ? messages.appendForMember(conversationId, memberId, key, content)
            : messages.appendForGuest(conversationId, guests.resolveForUpdate(guestToken), key, content));
    }

    // 잠금 순서는 메시지 쓰기와 같다: 비회원 자격 → 대화 행. 전이 저장과 전이 기록은 이 트랜잭션 하나로 함께 커밋 · 롤백된다.
    @Override
    public ConversationWebResponses.Detail requestHandoff(long conversationId, Long memberId, String guestToken) {
        return presenter.detail(memberId != null ? handoffs.requestForMember(conversationId, memberId)
            : handoffs.requestForGuest(conversationId, guests.resolveForUpdate(guestToken)));
    }

    @Override
    public ConversationWebResponses.Detail cancelHandoff(long conversationId, Long memberId, String guestToken) {
        return presenter.detail(memberId != null ? handoffs.cancelForMember(conversationId, memberId)
            : handoffs.cancelForGuest(conversationId, guests.resolveForUpdate(guestToken)));
    }
}
