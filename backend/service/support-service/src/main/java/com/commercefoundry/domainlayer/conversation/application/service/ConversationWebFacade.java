package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.presenter.ConversationWebPresenter;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.FaqTurnResult;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationResolutionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffNoticeProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ProductInquiry;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ShipmentInquiry;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
@Transactional
public class ConversationWebFacade implements ConversationWebUseCase {
    private final ConversationProcessor conversations;
    private final ConversationMessageProcessor messages;
    private final ConversationHandoffProcessor handoffs;
    private final ConversationResolutionProcessor resolutions;
    private final ConversationHandoffNoticeProcessor notices;
    private final GuestSessionProcessor guests;
    private final ConversationWebPresenter presenter;
    private final ConversationStreamProcessor streams;
    private final PlatformTransactionManager transactions;
    private final ObjectProvider<ConversationFaqTurnFacade> faqTurns;
    private final ObjectProvider<ConversationShipmentTurnFacade> shipmentTurns;
    private final ObjectProvider<ConversationCatalogAnswerTurnFacade> catalogTurns;

    // 비회원은 자격 행을 잠그고 열린 대화를 찾으므로 같은 세션의 동시 요청은 줄을 선다. 회원은 잠글 행이 없어 유니크가 패자를 409 SUPPORT_016 으로 막는다
    @Override
    public ConversationWebResponses.Detail open(Long memberId, String guestToken, ConversationOpenCommand command) {
        return detail(memberId != null ? conversations.openForMember(memberId, command.locale())
            : conversations.openForGuest(guests.resolveForUpdate(guestToken), command.locale()));
    }

    // Guest reads require a write transaction: credential locks survive through ownership and message reads.
    @Override
    public ConversationWebResponses.Detail get(long conversationId, Long memberId, String guestToken) {
        return detail(memberId != null ? conversations.getForMember(conversationId, memberId)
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
        return presenter.message(writeCustomerMessage(conversationId, memberId, guestToken, key, content).message());
    }

    /** 고객 메시지와 기존 WS 이벤트를 먼저 커밋하고, 자동 답변의 외부 조회는 커밋 뒤에 시도한다. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ConversationWebResponses.AppendedMessage appendWithFaq(
        long conversationId, Long memberId, String guestToken, String key, String content, boolean includeFaqAnswer
    ) {
        MessageAppendInfo write = new TransactionTemplate(transactions)
            .execute(status -> writeCustomerMessage(conversationId, memberId, guestToken, key, content));
        if (memberId != null && write.inserted()) {
            var orderId = ShipmentInquiry.orderId(content);
            ConversationShipmentTurnFacade shipment = orderId.isPresent() ? shipmentTurns.getIfAvailable() : null;
            if (shipment != null) {
                shipment.answer(memberId, write, orderId.getAsLong());
                return presenter.appendedMessage(write.message(), FaqTurnResult.NONE);
            }
        }
        // 상품 하나를 명시한 질문은 공개 상품 답변(#222, 기본 꺼짐)이 먼저 맡는다. 맡을 수 없는 턴은 게시 FAQ 턴이 그대로 이어받는다
        ConversationCatalogAnswerTurnFacade catalog = includeFaqAnswer && write.inserted() ? catalogTurns.getIfAvailable() : null;
        if (catalog != null) {
            var productId = ProductInquiry.productId(content);
            Optional<FaqTurnResult> handled = productId.isPresent() ? catalog.answer(memberId, guestToken, write, productId.getAsLong()) : Optional.empty();
            if (handled.isPresent()) {
                return presenter.appendedMessage(write.message(), handled.get());
            }
        }
        ConversationFaqTurnFacade faq = includeFaqAnswer ? faqTurns.getIfAvailable() : null;
        FaqTurnResult result = faq == null ? FaqTurnResult.NONE : faq.answer(conversationId, memberId, guestToken, write);
        return presenter.appendedMessage(write.message(), result);
    }

    private MessageAppendInfo writeCustomerMessage(long conversationId, Long memberId, String guestToken, String key, String content) {
        GuestSessionIdentity guest = memberId == null ? guests.resolveForUpdate(guestToken) : null;
        MessageAppendInfo write = guest == null ? messages.appendTrackedForMember(conversationId, memberId, key, content)
            : messages.appendTrackedForGuest(conversationId, guest, key, content);
        streams.publishAfterCommit(ConversationStreamProcessor.messageCreated(write.message()));
        if (write.inserted()) {
            handoffs.requestForInquiry(memberId, guest, write)
                .ifPresent(conversation -> streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(conversation)));
        }
        return write;
    }

    // 잠금 순서는 메시지 쓰기와 같다: 비회원 자격 → 대화 행. 전이 저장과 전이 기록은 이 트랜잭션 하나로 함께 커밋 · 롤백된다.
    // 상태 이벤트는 이관 outbox 와 같은 트랜잭션 경계 — 커밋 뒤에만 나간다
    @Override
    public ConversationWebResponses.Detail requestHandoff(long conversationId, Long memberId, String guestToken) {
        var result = memberId != null ? handoffs.requestForMember(conversationId, memberId)
            : handoffs.requestForGuest(conversationId, guests.resolveForUpdate(guestToken));
        if (result.transitioned()) {
            streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(result.conversation()));
        }
        return detail(result.conversation());
    }

    @Override
    public ConversationWebResponses.Detail cancelHandoff(long conversationId, Long memberId, String guestToken) {
        ConversationInfo conversation = memberId != null ? handoffs.cancelForMember(conversationId, memberId)
            : handoffs.cancelForGuest(conversationId, guests.resolveForUpdate(guestToken));
        streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(conversation));
        return detail(conversation);
    }

    // 잠금 순서와 상태 이벤트 경계는 이관 요청과 같다. 재요청(무변경)은 이벤트를 다시 보내지 않는다
    @Override
    public ConversationWebResponses.Detail confirmResolved(long conversationId, Long memberId, String guestToken, long answerMessageId) {
        var result = memberId != null ? resolutions.confirmForMember(conversationId, memberId, answerMessageId)
            : resolutions.confirmForGuest(conversationId, guests.resolveForUpdate(guestToken), answerMessageId);
        if (result.transitioned()) {
            streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(result.conversation()));
        }
        return detail(result.conversation());
    }

    // 상담원 대기 안내(#471)는 조회 시점 계산값이다 — 이관 트랜잭션 · 전이 · outbox 와 무관하고, 계산이 실패해도 안내만 빠진다
    private ConversationWebResponses.Detail detail(ConversationInfo conversation) {
        return presenter.detail(conversation, notices.noticeFor(conversation).orElse(null));
    }
}
