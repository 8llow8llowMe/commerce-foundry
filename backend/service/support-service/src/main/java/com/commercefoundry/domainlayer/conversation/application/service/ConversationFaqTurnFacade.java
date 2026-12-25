package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.FaqAnswerInfo;
import com.commercefoundry.domainlayer.conversation.application.info.FaqTurnResult;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.FaqAnswerStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.FaqDecisionProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeFaqEvidence;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.global.properties.SupportFaqAnswerProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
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
    // 판정 장애 이관의 잠금 재시도 — ConversationShipmentTurnFacade 와 같은 값
    private static final int LOCK_ATTEMPTS = 3;
    private static final Duration LOCK_RETRY_DELAY = Duration.ofMillis(25);

    private final ConversationMessageProcessor messages;
    private final FaqDecisionProcessor decisions;
    private final GuestSessionProcessor guests;
    private final KnowledgeProcessor knowledge;
    private final ConversationHandoffProcessor handoffs;
    private final ConversationStreamProcessor streams;
    private final FaqAnswerStreamProcessor answerStreams;
    private final SupportFaqAnswerProperties faqAnswer;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public ConversationFaqTurnFacade(ConversationMessageProcessor messages, FaqDecisionProcessor decisions, GuestSessionProcessor guests,
                                     KnowledgeProcessor knowledge, ConversationHandoffProcessor handoffs, ConversationStreamProcessor streams,
                                     FaqAnswerStreamProcessor answerStreams, SupportFaqAnswerProperties faqAnswer, Clock clock, PlatformTransactionManager transactionManager) {
        this.messages = messages;
        this.decisions = decisions;
        this.guests = guests;
        this.knowledge = knowledge;
        this.handoffs = handoffs;
        this.streams = streams;
        this.answerStreams = answerStreams;
        this.faqAnswer = faqAnswer;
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
            boolean permitted;
            try {
                permitted = decisions.permitsAnswer(id, write.message().id(), prepared.candidate().title());
            } catch (RuntimeException failure) {
                // 판정 호출 실패만 AI 장애로 본다(타임아웃 · 공급자 오류 · 응답 형식 등, 사용 한도 초과 제외). 저장 단계의 DB 예외는 이관하지 않는다.
                // 고객 메시지는 이미 저장됐다. 모델·원장의 본문이나 자격 증명은 로그에 싣지 않는다.
                log.warn("Support FAQ decision failed. type={}", failure.getClass().getSimpleName());
                if (faqAnswer.decisionFailureHandoff() && !budgetExceeded(failure) && handOffAfterDecisionFailure(id, memberId, guestToken, write)) {
                    return FaqTurnResult.NONE;
                }
                permitted = false;
            }
            if (permitted) {
                boolean streaming = faqAnswer.streamEnabled();
                boolean shown = streaming && streamBeforeSave(id, memberId, guestToken, write, prepared);
                Supplier<FaqAnswerInfo> save = () -> transactions.execute(tx -> save(lock(id, memberId, guestToken), write, prepared.candidate()));
                try {
                    // 문장 트랜잭션을 멈춘 경합이 저장까지 이어져 승인된 답변을 놓치지 않게 한다. 꺼져 있으면 기존처럼 한 번만 시도한다(#222)
                    FaqAnswerInfo saved = streaming ? retryBusyConversation(save) : save.get();
                    if (saved != null) {
                        return new FaqTurnResult(saved, null);
                    }
                } catch (RuntimeException failure) {
                    // 고객 메시지는 이미 저장됐다. 원장·DB의 본문이나 자격 증명은 로그에 싣지 않는다.
                    log.warn("Support FAQ turn failed. type={}", failure.getClass().getSimpleName());
                }
                if (shown) {
                    discardStreamed(id, write);
                }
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
        // 민감 정보(마스킹 전 원문 판정)는 비회원 이관이 꺼져 이관되지 않은 턴에서도 후보 조회 · 모델 판정 없이 고정 안내로 보낸다(#471)
        if (write.sensitiveContent() || decisions.requiresHumanReview(source.get().content())) {
            return receivesNewAnswer(conversation, write) ? Preparation.NOTICE : null;
        }

        KnowledgeLocale locale = knowledgeLocale(conversation);
        if (!write.inserted()) {
            return messages.findStoredAi(conversation.id(), sourceId)
                .filter(message -> message.knowledgeDocumentId() != null && message.knowledgeRevisionNumber() != null)
                .filter(message -> knowledge.lockCurrentFaqBody(message.knowledgeDocumentId(), message.knowledgeRevisionNumber(), locale, clock).isPresent())
                .map(message -> new Preparation(null, null, FaqAnswerInfo.from(message))).orElse(null);
        }
        if (!receivesNewAnswer(conversation, write)) {
            return null;
        }
        return knowledge.exactFaq(source.get().content(), locale, clock.instant())
            .flatMap(evidence -> knowledge.lockCurrentFaqBody(evidence.documentId(), evidence.revisionNumber(), locale, clock)
                .filter(messages::canStoreGroundedAi).map(body -> new Preparation(evidence, body, null)))
            .orElse(Preparation.NOTICE);
    }

    /**
     * 저장할 답변을 검사를 통과한 문장부터 실시간 연결로 먼저 보낸다(#222, 기본 꺼짐). 문장마다 짧은 새 트랜잭션에서 대화를 잠그고 이 턴이 여전히 최신인지와
     * 게시본이 그대로인지 다시 본 뒤 커밋 뒤에 낸다 — 상담원 수락 · 새 메시지 · 철회가 먼저 커밋되면 그 뒤 문장은 나가지 않는다. 잠금 경합도 다시 시도하지 않고 멈춘다.
     * 멈춰도 저장 경로는 그대로 탄다. 최종 본문은 운영자가 승인한 게시본이고 저장이 같은 조건을 다시 확인한다.
     *
     * @return 보낸 문장이 화면에 남아 있는가 — 저장되지 않으면 거둬야 한다
     */
    private boolean streamBeforeSave(long id, Long memberId, String guestToken, MessageAppendInfo write, Preparation prepared) {
        KnowledgeFaqEvidence candidate = prepared.candidate();
        FaqAnswerStreamProcessor.Result result = answerStreams.stream(prepared.body(), (index, sentence) ->
            Boolean.TRUE.equals(transactions.execute(tx -> {
                Conversation conversation = lock(id, memberId, guestToken);
                if (!receivesNewAnswer(conversation, write)
                    || knowledge.lockCurrentFaqBody(candidate.documentId(), candidate.revisionNumber(), knowledgeLocale(conversation), clock)
                    .filter(prepared.body()::equals).isEmpty()) {
                    return false;
                }
                streams.publishAfterCommit(ConversationStreamEvent.answerDelta(id, write.message().id(), write.message().seq(), index, sentence));
                return true;
            })));
        if (result.stopped() && result.sent() > 0) {
            discardStreamed(id, write);
            return false;
        }
        return result.sent() > 0;
    }

    private void discardStreamed(long id, MessageAppendInfo write) {
        try {
            streams.publishNow(ConversationStreamEvent.answerDiscarded(id, write.message().id(), write.message().seq()));
        } catch (RuntimeException failure) {
            log.warn("Support FAQ answer stream discard failed. type={}", failure.getClass().getSimpleName());
        }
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
            .map(body -> {
                Message answer = messages.storeGroundedAi(conversation, sourceId, body, candidate.documentId(), candidate.revisionNumber());
                // 응답을 잃은 탭과 다른 탭도 새로고침 없이 받는다. 저장이 롤백되면 나가지 않는다(#222)
                streams.publishAfterCommit(ConversationStreamProcessor.faqAnswerCreated(MessageInfo.from(answer)));
                return FaqAnswerInfo.from(answer);
            })
            .orElse(null);
    }

    /**
     * 판정 호출이 실패한 턴을 상담원 대기에 올린다(SYSTEM · AI_FAILURE). 새 트랜잭션에서 대화를 다시 잠그고, 이 턴의 고객 메시지가 여전히 마지막이며
     * AI_ACTIVE · 같은 버전일 때만 올린다 — 그 사이 상담원이 받았거나 새 메시지가 왔으면 아무것도 바꾸지 않는다. 비회원은 비회원 이관이 켜진 경우만.
     * 대화 · 비회원 세션 잠금은 NOWAIT 이라 같은 키 재전송 · 비회원 조회와 겹치면 LOCK_UNAVAILABLE 이 난다. 재전송은 다시 판정하지 않으므로 여기서 놓치면
     * 이 턴은 영영 이관되지 않는다 — 배송 턴과 같은 짧은 재시도로 감싼다. 판정(원격 호출)은 반복하지 않는다.
     * 재시도를 다 쓰거나 다른 이유로 실패하면 롤백하고 false — 호출자는 고정 안내로 떨어진다. 고객 메시지는 이미 커밋됐으므로 응답을 실패시키지 않는다.
     */
    private boolean handOffAfterDecisionFailure(long id, Long memberId, String guestToken, MessageAppendInfo write) {
        try {
            return Boolean.TRUE.equals(retryBusyConversation(() -> transactions.execute(tx -> {
                Conversation conversation = lock(id, memberId, guestToken);
                if (!receivesNewAnswer(conversation, write) || !handoffs.acceptsAutomationFailure(conversation)) {
                    return false;
                }
                ConversationInfo waiting = handoffs.requestForAutomationFailure(conversation);
                streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(waiting));
                return true;
            })));
        } catch (RuntimeException failure) {
            log.warn("Support FAQ decision failure handoff unavailable. type={}", failure.getClass().getSimpleName());
            return false;
        }
    }

    /** {@link ConversationShipmentTurnFacade} 와 같은 상한 · 지연 · 인터럽트 처리. 대화 · 비회원 세션의 짧은 NOWAIT 경합만 다시 시도한다. */
    private static <T> T retryBusyConversation(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return work.get();
            } catch (RuntimeException failure) {
                if (!lockUnavailable(failure) || attempt >= LOCK_ATTEMPTS) {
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

    private static boolean lockUnavailable(RuntimeException failure) {
        return failure instanceof ConversationException conversation && conversation.getErrorCode() == ConversationErrorCode.LOCK_UNAVAILABLE
            || GuestSessionProcessor.isLockUnavailable(failure);
    }

    /**
     * 운영자가 정한 AI 사용 한도 초과는 이관하지 않는다 — 한도가 풀릴 때까지 모든 FAQ 턴이 상담원 대기로 몰리는 것을 막는다(고정 안내로 답한다).
     * ai-core 는 {@link AiException} 을 감싸지 않고 그대로 던지지만, 감싸여 와도 놓치지 않게 원인 사슬을 함께 본다.
     */
    private static boolean budgetExceeded(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause() == current ? null : current.getCause()) {
            if (current instanceof AiException ai) {
                return ai.reason() == AiException.Reason.BUDGET_EXCEEDED;
            }
        }
        return false;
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

    /** @param body 잠금 아래 읽은 게시 본문 — {@code candidate} 가 있을 때만 */
    private record Preparation(KnowledgeFaqEvidence candidate, String body, FaqAnswerInfo replay) {
        private static final Preparation NOTICE = new Preparation(null, null, null);
    }
}
