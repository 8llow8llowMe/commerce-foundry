package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.info.FaqAnswerInfo;
import com.commercefoundry.domainlayer.conversation.application.info.FaqTurnResult;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.FaqDecisionProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeFaqEvidence;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 고객 메시지 커밋 뒤에 실행한다. 원장과 모델을 부르는 동안에는 DB 잠금을 보유하지 않는다. */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "support.ai", name = "enabled", havingValue = "true")
public class ConversationFaqTurnFacade {

    private final ConversationMessageProcessor messages;
    private final FaqDecisionProcessor decisions;
    private final GuestSessionProcessor guests;
    private final KnowledgeProcessor knowledge;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public ConversationFaqTurnFacade(ConversationMessageProcessor messages, FaqDecisionProcessor decisions, GuestSessionProcessor guests,
                                     KnowledgeProcessor knowledge, Clock clock, PlatformTransactionManager transactionManager) {
        this.messages = messages;
        this.decisions = decisions;
        this.guests = guests;
        this.knowledge = knowledge;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public FaqTurnResult answer(long id, Long memberId, String guestToken, MessageAppendInfo write) {
        Preparation prepared;
        try {
            prepared = transactions.execute(tx -> prepare(lock(id, memberId, guestToken), write));
        } catch (RuntimeException failure) {
            log.warn("Support FAQ turn preparation failed. type={}", failure.getClass().getSimpleName());
            return FaqTurnResult.NONE;
        }
        if (prepared == null) {
            return FaqTurnResult.NONE;
        }
        if (prepared.replay() != null) {
            return new FaqTurnResult(prepared.replay(), null);
        }
        if (prepared.candidate() != null) {
            try {
                if (decisions.permitsAnswer(id, write.message().id(), prepared.candidate().title())) {
                    FaqAnswerInfo saved = transactions.execute(tx -> save(lock(id, memberId, guestToken), write, prepared.candidate()));
                    if (saved != null) {
                        return new FaqTurnResult(saved, null);
                    }
                }
            } catch (RuntimeException failure) {
                // 고객 메시지는 이미 저장됐다. 모델·원장·DB의 본문이나 자격 증명은 로그에 싣지 않는다.
                log.warn("Support FAQ turn failed. type={}", failure.getClass().getSimpleName());
            }
        }
        try {
            return transactions.execute(tx -> safeNotice(lock(id, memberId, guestToken), write));
        } catch (RuntimeException failure) {
            log.warn("Support FAQ notice eligibility unavailable. type={}", failure.getClass().getSimpleName());
            return FaqTurnResult.NONE;
        }
    }

    private Preparation prepare(Conversation conversation, MessageAppendInfo write) {
        long sourceId = write.message().id();
        if (conversation.status() != ConversationStatus.AI_ACTIVE) {
            return null;
        }
        Optional<Message> source = messages.findSource(conversation, sourceId);
        if (source.isEmpty()) {
            return null;
        }
        if (decisions.requiresHumanReview(source.get().content())) {
            return receivesNewAnswer(conversation, write) ? new Preparation(null, null) : null;
        }

        KnowledgeLocale locale = knowledgeLocale(conversation);
        if (!write.inserted()) {
            return messages.findStoredAi(conversation.id(), sourceId)
                .filter(message -> message.knowledgeDocumentId() != null && message.knowledgeRevisionNumber() != null)
                .filter(message -> knowledge.lockCurrentFaqBody(message.knowledgeDocumentId(), message.knowledgeRevisionNumber(), locale, clock).isPresent())
                .map(message -> new Preparation(null, FaqAnswerInfo.from(message))).orElse(null);
        }
        if (!receivesNewAnswer(conversation, write)) {
            return null;
        }
        KnowledgeFaqEvidence candidate = knowledge.exactFaq(source.get().content(), locale, clock.instant())
            .filter(evidence -> knowledge.lockCurrentFaqBody(evidence.documentId(), evidence.revisionNumber(), locale, clock)
                .filter(messages::canStoreGroundedAi).isPresent())
            .orElse(null);
        return new Preparation(candidate, null);
    }

    private FaqAnswerInfo save(Conversation conversation, MessageAppendInfo write, KnowledgeFaqEvidence candidate) {
        if (!receivesNewAnswer(conversation, write)) {
            return null;
        }
        long sourceId = write.message().id();
        KnowledgeLocale locale = knowledgeLocale(conversation);
        boolean stillUnambiguous = messages.findSource(conversation, sourceId)
            .flatMap(source -> knowledge.exactFaq(source.content(), locale, clock.instant()))
            .filter(current -> current.documentId() == candidate.documentId() && current.revisionNumber() == candidate.revisionNumber())
            .isPresent();
        if (!stillUnambiguous || messages.findStoredAi(conversation.id(), sourceId).isPresent()) {
            return null;
        }
        return knowledge.lockCurrentFaqBody(candidate.documentId(), candidate.revisionNumber(), locale, clock)
            .map(body -> FaqAnswerInfo.from(messages.storeGroundedAi(conversation, sourceId, body, candidate.documentId(), candidate.revisionNumber())))
            .orElse(null);
    }

    private FaqTurnResult safeNotice(Conversation conversation, MessageAppendInfo write) {
        if (!receivesNewAnswer(conversation, write) || messages.findSource(conversation, write.message().id()).isEmpty()) {
            return FaqTurnResult.NONE;
        }
        return new FaqTurnResult(null, notice(conversation.locale()));
    }

    private Conversation lock(long id, Long memberId, String guestToken) {
        return memberId != null ? messages.lockForMember(id, memberId) : messages.lockForGuest(id, guests.resolveForUpdate(guestToken));
    }

    private static boolean receivesNewAnswer(Conversation conversation, MessageAppendInfo write) {
        return conversation.status() == ConversationStatus.AI_ACTIVE && write.inserted() && write.conversationVersion() != null
            && Objects.equals(conversation.version(), write.conversationVersion()) && conversation.lastSeq() == write.message().seq();
    }

    private static KnowledgeLocale knowledgeLocale(Conversation conversation) {
        return switch (conversation.locale()) {
            case KO -> KnowledgeLocale.KO;
            case EN -> KnowledgeLocale.EN;
        };
    }

    private static String notice(ConversationLocale locale) {
        return switch (locale) {
            case KO -> "자동 답변을 확인하지 못했습니다. 상담 안내를 확인해 주세요.";
            case EN -> "We could not verify an automatic answer. Please check the support guidance.";
        };
    }

    private record Preparation(KnowledgeFaqEvidence candidate, FaqAnswerInfo replay) {
    }
}
