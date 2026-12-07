package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ShipmentAnswerProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import java.time.Duration;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** 고객 메시지가 커밋된 뒤 조회하고, 배송 답변 또는 이관 전에 대화가 같은 턴인지 확인한다. */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "support.shipment-answer", name = "enabled", havingValue = "true")
public class ConversationShipmentTurnFacade {
    private static final int LOCK_ATTEMPTS = 3;
    private static final Duration LOCK_RETRY_DELAY = Duration.ofMillis(25);

    private final ConversationMessageProcessor messages;
    private final ConversationHandoffProcessor handoffs;
    private final ConversationStreamProcessor streams;
    private final ShipmentAnswerProcessor shipmentAnswers;
    private final PlatformTransactionManager transactions;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void answer(long memberId, MessageAppendInfo write, long orderId) {
        var tx = new TransactionTemplate(transactions);
        long conversationId = write.message().conversationId();
        try {
            Long owner = retryBusyConversation(tx, status -> {
                Conversation conversation = messages.lockForMember(conversationId, memberId);
                return isCurrent(conversation, write) ? conversation.memberId() : null;
            });
            if (owner == null) {
                return;
            }
            ShipmentAnswerProcessor.Answer answer = shipmentAnswers.resolve(orderId, owner);
            retryBusyConversation(tx, status -> {
                save(conversationId, owner, write, answer);
                return null;
            });
        } catch (RuntimeException failure) {
            // 원본 고객 메시지는 이미 커밋됐다. 민감한 식별자나 예외 본문을 남기지 않는다.
            log.warn("Support shipment turn could not be finalized. type={}", failure.getClass().getSimpleName());
        }
    }

    /** 재생 요청의 짧은 NOWAIT 경합만 다시 확인하며, 원격 조회는 반복하지 않는다. */
    private static <T> T retryBusyConversation(TransactionTemplate tx, TransactionCallback<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(work);
            } catch (ConversationException failure) {
                if (failure.getErrorCode() != ConversationErrorCode.LOCK_UNAVAILABLE || attempt >= LOCK_ATTEMPTS) {
                    throw failure;
                }
                try {
                    Thread.sleep(LOCK_RETRY_DELAY);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw failure;
                }
            }
        }
    }

    private void save(long conversationId, long owner, MessageAppendInfo write, ShipmentAnswerProcessor.Answer answer) {
        Conversation conversation = messages.lockForMember(conversationId, owner);
        if (!isCurrent(conversation, write)) {
            return;
        }
        if (answer == ShipmentAnswerProcessor.Answer.DEPENDENCY_FAILURE) {
            var waiting = handoffs.requestForAutomationFailure(conversation);
            streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(waiting));
        } else {
            var message = messages.storeShipmentAnswer(conversation, write.message().id(), answer.text(conversation.locale()));
            streams.publishAfterCommit(ConversationStreamProcessor.shipmentAnswerCreated(message));
        }
    }

    private static boolean isCurrent(Conversation conversation, MessageAppendInfo write) {
        return write.inserted() && conversation.status() == ConversationStatus.AI_ACTIVE
            && Objects.equals(conversation.version(), write.conversationVersion()) && conversation.lastSeq() == write.message().seq();
    }
}
