package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.application.info.FaqTurnResult;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.ApprovedProduct;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.Proposal;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.Readiness;
import com.commercefoundry.domainlayer.conversation.application.service.processor.AutomaticTurnSupport;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CatalogAnswerProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CatalogToolSelectionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationCatalogFactTurnProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.properties.SupportFaqAnswerProperties;
import java.util.Optional;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 고객이 상품 하나를 명시한 질문에 공개 상품 · 사이즈표 사실로 답한다(#222, 기본 꺼짐). 모델은 등록된 읽기 도구 이름만 고르고, 상품은 원문에서, 회원 · 비회원은
 * 인증 인자와 잠근 대화 행에서 정한다. 모델과 공개 원천을 부르는 동안 DB 잠금을 보유하지 않으며, 저장은 같은 잠금 트랜잭션에서 최신 턴임을 다시 본 뒤에만 한다.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = {"support.ai.enabled", "support.catalog-answer.enabled"}, havingValue = "true")
public class ConversationCatalogAnswerTurnFacade {

    private final ConversationCatalogFactTurnFacade facts;
    private final ConversationCatalogFactTurnProcessor turns;
    private final CatalogToolSelectionProcessor selections;
    private final CatalogAnswerProcessor answers;
    private final ConversationMessageProcessor messages;
    private final GuestSessionProcessor guests;
    private final ConversationHandoffProcessor handoffs;
    private final ConversationStreamProcessor streams;
    private final SupportFaqAnswerProperties faqAnswer;
    private final TransactionTemplate transactions;

    public ConversationCatalogAnswerTurnFacade(ConversationCatalogFactTurnFacade facts, ConversationCatalogFactTurnProcessor turns,
                                               CatalogToolSelectionProcessor selections, CatalogAnswerProcessor answers,
                                               ConversationMessageProcessor messages, GuestSessionProcessor guests, ConversationHandoffProcessor handoffs,
                                               ConversationStreamProcessor streams, SupportFaqAnswerProperties faqAnswer,
                                               PlatformTransactionManager transactionManager) {
        this.facts = facts;
        this.turns = turns;
        this.selections = selections;
        this.answers = answers;
        this.messages = messages;
        this.guests = guests;
        this.handoffs = handoffs;
        this.streams = streams;
        this.faqAnswer = faqAnswer;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * @param productId 서버가 고객 원문에서 읽은 상품
     * @return 이 턴을 맡았으면 결과(저장한 답변은 이력 · 실시간 연결로만 나간다), 맡을 수 없는 턴이면 빈 값 — 게시 FAQ 턴이 이어받는다
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<FaqTurnResult> answer(Long memberId, String guestToken, MessageAppendInfo write, long productId) {
        Conversation accepted;
        try {
            accepted = inCurrentTurn(memberId, guestToken, write, Function.identity());
        } catch (RuntimeException failure) {
            log.warn("Support catalog answer turn preparation failed. type={}", failure.getClass().getSimpleName());
            return Optional.empty();
        }
        if (accepted == null) {
            return Optional.empty();
        }
        Optional<AiToolCall> call;
        try {
            call = selections.select(accepted.id(), write.message().id(), write.message().content(), productId);
        } catch (RuntimeException failure) {
            // 고객 메시지는 이미 저장됐다. 모델 · 원장의 본문이나 자격 증명은 로그에 싣지 않는다.
            log.warn("Support catalog tool selection failed. type={}", failure.getClass().getSimpleName());
            return Optional.of(finish(memberId, guestToken, write, faqAnswer.decisionFailureHandoff() && !AutomaticTurnSupport.budgetExceeded(failure)));
        }
        if (call.isPresent() && stored(memberId, guestToken, write, accepted, productId, call.get())) {
            return Optional.of(FaqTurnResult.NONE);
        }
        // 맞는 도구가 없거나, 근거가 없거나 바뀌었거나, 틀로 옮길 수 없는 답이다 — 추측하지 않고 상담원에게 넘긴다
        return Optional.of(finish(memberId, guestToken, write, true));
    }

    private boolean stored(Long memberId, String guestToken, MessageAppendInfo write, Conversation accepted, long productId, AiToolCall call) {
        try {
            var approval = new ApprovedProduct(accepted.id(), write.message().id(), productId);
            Proposal proposal = facts.prepareProposal(memberId, guestToken, write, approval, call).orElse(null);
            if (proposal == null) {
                return false;
            }
            var answer = answers.render(proposal.evidence(), accepted.locale()).orElse(null);
            return answer != null && facts.assessReadiness(memberId, guestToken, proposal) == Readiness.READY && save(memberId, guestToken, write, proposal, answer);
        } catch (RuntimeException failure) {
            log.warn("Support catalog answer turn failed. type={}", failure.getClass().getSimpleName());
            return false;
        }
    }

    /** 마지막 판정과 저장은 같은 트랜잭션이다 — 그 사이 상담원이 받았거나 새 메시지가 왔으면 아무것도 쓰지 않는다. 이벤트는 커밋 뒤에만 나간다. */
    private boolean save(Long memberId, String guestToken, MessageAppendInfo write, Proposal proposal, CatalogAnswerProcessor.Answer answer) {
        return Boolean.TRUE.equals(AutomaticTurnSupport.retryBusyConversation(() -> transactions.execute(tx -> {
            Conversation conversation = facts.lockProposalTurn(memberId, guestToken, proposal);
            if (conversation == null) {
                return false;
            }
            var stored = messages.storeCatalogAnswer(conversation, write.message().id(), answer.text(), answer.sourceId(), answer.evidenceHash());
            streams.publishAfterCommit(ConversationStreamProcessor.catalogAnswerCreated(stored));
            return true;
        }), GuestSessionProcessor::isLockUnavailable));
    }

    /**
     * 답하지 못한 턴을 끝낸다. 잠근 뒤 이 턴이 최신이 아니면 아무것도 바꾸지 않는다.
     * {@code handoff} 가 아니거나 비회원 이관이 꺼져 있으면 고정 안내를, 그 밖에는 상담원 대기(SYSTEM · AI_FAILURE)에 올린다.
     * 이관 트랜잭션이 실패하면 새 트랜잭션에서 턴을 다시 확인하고 고정 안내로 한 번 더 끝낸다. 그것도 실패하면 안내 없이 끝낸다 — 고객 메시지는 이미 저장됐다.
     */
    private FaqTurnResult finish(Long memberId, String guestToken, MessageAppendInfo write, boolean handoff) {
        if (handoff) {
            try {
                return close(memberId, guestToken, write, true);
            } catch (RuntimeException failure) {
                log.warn("Support catalog answer handoff unavailable. type={}", failure.getClass().getSimpleName());
            }
        }
        try {
            return close(memberId, guestToken, write, false);
        } catch (RuntimeException failure) {
            log.warn("Support catalog answer turn could not be finalized. type={}", failure.getClass().getSimpleName());
            return FaqTurnResult.NONE;
        }
    }

    private FaqTurnResult close(Long memberId, String guestToken, MessageAppendInfo write, boolean handoff) {
        FaqTurnResult result = inCurrentTurn(memberId, guestToken, write, conversation -> {
            if (!handoff || !handoffs.acceptsAutomationFailure(conversation)) {
                return new FaqTurnResult(null, AutomaticTurnSupport.notice(conversation.locale()));
            }
            streams.publishAfterCommit(ConversationStreamProcessor.statusChanged(handoffs.requestForAutomationFailure(conversation)));
            return FaqTurnResult.NONE;
        });
        return result == null ? FaqTurnResult.NONE : result;
    }

    /** 소유자 자격과 대화를 잠그고 이 턴이 최신일 때만 실행한다. 아니면 {@code null}. */
    private <T> T inCurrentTurn(Long memberId, String guestToken, MessageAppendInfo write, Function<Conversation, T> work) {
        return AutomaticTurnSupport.retryBusyConversation(() -> transactions.execute(tx -> {
            Conversation conversation = turns.lockCurrent(write, memberId, memberId == null ? guests.resolveForUpdate(guestToken) : null);
            return conversation == null ? null : work.apply(conversation);
        }), GuestSessionProcessor::isLockUnavailable);
    }
}
