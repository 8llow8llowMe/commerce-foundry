package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.ai.client.AiContent.ToolResult;
import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationCatalogFactTurnProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 커밋된 고객 턴의 공개 근거를 확인한다. 응답 저장과 이벤트 발행은 수행하지 않는다. */
@Slf4j
@Service
public class ConversationCatalogFactTurnFacade {

    private final ConversationMessageProcessor messages;
    private final GuestSessionProcessor guests;
    private final ConversationCatalogFactTurnProcessor turns;
    private final TransactionTemplate checks;

    public ConversationCatalogFactTurnFacade(ConversationMessageProcessor messages, GuestSessionProcessor guests,
                                            ConversationCatalogFactTurnProcessor turns,
                                            PlatformTransactionManager transactionManager) {
        this.messages = messages;
        this.guests = guests;
        this.turns = turns;
        this.checks = new TransactionTemplate(transactionManager);
        this.checks.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 신뢰된 호출자가 고른 승인 상품과 신규 저장 영수증을 받는다. 공개 원천을 읽는 동안 DB 잠금을 보유하지 않는다. */
    @Transactional(propagation = Propagation.NEVER)
    public Optional<ToolResult> read(Long memberId, String guestToken, MessageAppendInfo write, ApprovedProduct approval, AiToolCall call) {
        if (!write.inserted() || approval == null || !approval.matches(write)) {
            return Optional.empty();
        }
        try {
            var prepared = current(memberId, guestToken, write);
            if (prepared == null) {
                return Optional.empty();
            }
            var registered = turns.register(approval.productId(), prepared.locale());
            ToolResult first = registered.execute(call);
            if (first.error() || !prepared.equals(current(memberId, guestToken, write))) {
                return Optional.empty();
            }
            // 공개 출처 ID는 리비전이 아니다. 같은 승인 쿼리의 구조화된 사실도 다시 비교한다.
            ToolResult confirmed = registered.execute(call);
            if (!first.equals(confirmed) || !prepared.equals(current(memberId, guestToken, write))) {
                return Optional.empty();
            }
            return Optional.of(confirmed);
        } catch (RuntimeException failure) {
            log.warn("Support catalog fact turn could not be verified. type={}", failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private Conversation current(Long memberId, String guestToken, MessageAppendInfo write) {
        long id = write.message().conversationId();
        return checks.execute(tx -> {
            Conversation conversation = memberId != null ? messages.lockForMember(id, memberId)
                : messages.lockForGuest(id, guests.resolveForUpdate(guestToken));
            return turns.canReadFacts(conversation, write) ? conversation : null;
        });
    }

    /** 서버가 이 턴에 부여한 공개 상품 선택. 웹 요청이나 도구 인수에서 만들지 않는다. */
    public record ApprovedProduct(long conversationId, long sourceMessageId, long productId) {

        private boolean matches(MessageAppendInfo write) {
            return productId > 0 && conversationId > 0 && sourceMessageId > 0
                && conversationId == write.message().conversationId() && sourceMessageId == write.message().id();
        }
    }
}
