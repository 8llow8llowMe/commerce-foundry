package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객 · 비회원의 해결 확인(#1783). 대화 행을 잠근 뒤 판정하고, 전이 저장(@Version)과 전이 기록을 호출자 트랜잭션 하나에 쓴다.
 * AI 답변 저장도 같은 행을 잠그고 AI_ACTIVE 를 다시 보므로 확인 뒤에는 답변이 더 저장되지 않는다. 그래서 확인한 답변은 언제나 마지막 순번의 메시지다.
 *
 * <p>판정 순서: 소유(남의 대화 404) → AI_ACTIVE 나 고객이 이미 확인한 해결이 아니면 409 SUPPORT_020 → 마지막 공개 AI 답변이 아니면 409 SUPPORT_025
 * → 이미 확인한 해결이면 무변경 → 전이.
 */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ConversationResolutionProcessor {
    private final ConversationMessageProcessor conversationMessages;
    private final ConversationRepositoryPort conversations;
    private final MessageRepositoryPort messages;
    private final ConversationEventRepositoryPort events;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;

    public ResolutionResult confirmForMember(long id, long memberId, long answerMessageId) {
        return confirm(conversationMessages.lockForMember(id, memberId), ConversationActorType.CUSTOMER, answerMessageId);
    }

    public ResolutionResult confirmForGuest(long id, GuestSessionIdentity guest, long answerMessageId) {
        return confirm(conversationMessages.lockForGuest(id, guest), ConversationActorType.GUEST, answerMessageId);
    }

    private ResolutionResult confirm(Conversation conversation, ConversationActorType actor, long answerMessageId) {
        boolean alreadyConfirmed = conversation.resolvedByCustomer();
        if (conversation.status() != ConversationStatus.AI_ACTIVE && !alreadyConfirmed) {
            throw new ConversationException(ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        }
        messages.findByIdAndConversationIdAndAuthorType(answerMessageId, conversation.id(), MessageAuthorType.AI)
            .filter(answer -> answer.seq() == conversation.lastSeq() && answer.isPublicAiAnswer(conversation.memberId() != null))
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.RESOLUTION_ANSWER_MISMATCH));
        if (alreadyConfirmed) {
            return new ResolutionResult(ConversationInfo.from(conversation), false);
        }

        Conversation.Transition transition = conversation.confirmResolved(actor, clock.instant());
        Conversation saved = conversations.saveAndFlush(transition.conversation());
        events.append(ids.generateId(), transition.event());
        return new ResolutionResult(ConversationInfo.from(saved), true);
    }

    public record ResolutionResult(ConversationInfo conversation, boolean transitioned) {
    }
}
