package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiContent;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.FaqTurnResult;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.ApprovedProduct;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.Proposal;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogFactTurnFacade.Readiness;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CatalogAnswerProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CatalogToolSelectionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationCatalogFactTurnProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.properties.SupportFaqAnswerProperties;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.PlatformTransactionManager;

/** 한 턴의 끝처리 분기(#222)를 본다. 실제 잠금 · 저장은 웹 · PostgreSQL 시험이 본다. */
class ConversationCatalogAnswerTurnFacadeTest {

    private static final long CONVERSATION = 11L;
    private static final long MEMBER = 7L;
    private static final long SOURCE = 100L;
    private static final long PRODUCT = 90071992547409931L;
    private static final String QUESTION = "상품번호 [CARD] 옵션이 뭔가요?";
    private static final FaqTurnResult NOTICE = new FaqTurnResult(null, "자동 답변을 확인하지 못했습니다. 상담 안내를 확인해 주세요.");
    private static final AiToolCall CALL = new AiToolCall("catalog-100", "read_public_product", "{\"productId\":\"" + PRODUCT + "\"}");
    private static final CatalogAnswerProcessor.Answer ANSWER = new CatalogAnswerProcessor.Answer("상품 이름: 저고리", "public-product:" + PRODUCT, "ab".repeat(32));
    private static final MessageAppendInfo WRITE = new MessageAppendInfo(
        new MessageInfo(SOURCE, CONVERSATION, 2, MessageAuthorType.CUSTOMER, MessageStatus.COMPLETED, QUESTION), true, 5L, false);
    private static final Conversation CURRENT = new Conversation(CONVERSATION, MEMBER, null, ConversationLocale.KO, ConversationChannel.WEB,
        ConversationStatus.AI_ACTIVE, 2, 5L);
    private static final ConversationInfo WAITING = new ConversationInfo(CONVERSATION, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.WAITING_AGENT, 2);
    private static final MessageInfo STORED = new MessageInfo(101L, CONVERSATION, 3, MessageAuthorType.AI, MessageStatus.COMPLETED, ANSWER.text());

    private final ConversationCatalogFactTurnFacade facts = mock(ConversationCatalogFactTurnFacade.class);
    private final ConversationCatalogFactTurnProcessor turns = mock(ConversationCatalogFactTurnProcessor.class);
    private final CatalogToolSelectionProcessor selections = mock(CatalogToolSelectionProcessor.class);
    private final CatalogAnswerProcessor answers = mock(CatalogAnswerProcessor.class);
    private final ConversationMessageProcessor messages = mock(ConversationMessageProcessor.class);
    private final ConversationHandoffProcessor handoffs = mock(ConversationHandoffProcessor.class);
    private final ConversationStreamProcessor streams = mock(ConversationStreamProcessor.class);
    private final Proposal proposal = mock(Proposal.class);

    @Test
    void turnThatCannotBeTakenIsLeftToTheFaqTurnBeforeAnyModelCall() {
        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).isEmpty();
        when(turns.lockCurrent(WRITE, MEMBER, null)).thenThrow(new IllegalStateException("synthetic"));
        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).isEmpty();
        verifyNoInteractions(selections, facts, answers, messages, handoffs, streams);
    }

    @ParameterizedTest
    @EnumSource(value = AiException.Reason.class, names = "BUDGET_EXCEEDED", mode = EnumSource.Mode.EXCLUDE)
    void modelFailureFollowsTheDecisionFailureHandoffSetting(AiException.Reason reason) {
        stubCurrentTurn();
        when(selections.select(CONVERSATION, SOURCE, QUESTION, PRODUCT)).thenThrow(new AiException(reason, "synthetic"));

        assertThat(facade(false).answer(MEMBER, null, WRITE, PRODUCT)).contains(NOTICE);
        verify(handoffs, never()).requestForAutomationFailure(any());

        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).contains(FaqTurnResult.NONE);
        assertHandedOffOnce();
    }

    @Test
    void budgetDenialNeverHandsOffEvenWhenWrapped() {
        stubCurrentTurn();
        when(selections.select(CONVERSATION, SOURCE, QUESTION, PRODUCT))
            .thenThrow(new IllegalStateException("wrapper", new AiException(AiException.Reason.BUDGET_EXCEEDED, "synthetic")));

        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).contains(NOTICE);
        verify(handoffs, never()).requestForAutomationFailure(any());
        verifyNoInteractions(facts, streams);
    }

    /** 근거로 답할 수 없는 턴은 모델 장애가 아니므로 장애 이관 설정과 무관하게 상담원에게 넘긴다. */
    @ParameterizedTest
    @ValueSource(strings = {"no-tool", "no-proposal", "not-rendered", "changed", "ineligible", "read-failure"})
    void unanswerableTurnHandsOffRegardlessOfTheModelFailureSetting(String kind) {
        stubAnswerableTurn();
        switch (kind) {
            case "no-tool" -> when(selections.select(CONVERSATION, SOURCE, QUESTION, PRODUCT)).thenReturn(Optional.empty());
            case "no-proposal" -> when(facts.prepareProposal(eq(MEMBER), any(), eq(WRITE), any(), eq(CALL))).thenReturn(Optional.empty());
            case "not-rendered" -> when(answers.render(any(), any())).thenReturn(Optional.empty());
            case "changed" -> when(facts.assessReadiness(MEMBER, null, proposal)).thenReturn(Readiness.NEEDS_HANDOFF_REVIEW);
            case "ineligible" -> when(facts.assessReadiness(MEMBER, null, proposal)).thenReturn(Readiness.INELIGIBLE);
            default -> when(facts.assessReadiness(MEMBER, null, proposal)).thenThrow(new IllegalStateException("synthetic"));
        }

        assertThat(facade(false).answer(MEMBER, null, WRITE, PRODUCT)).contains(FaqTurnResult.NONE);

        assertHandedOffOnce();
        verify(messages, never()).storeCatalogAnswer(any(), anyLong(), any(), any(), any());
    }

    @Test
    void briefLockContentionAtTheFinalWriteIsRetriedWithoutAnotherExternalCall() {
        stubAnswerableTurn();
        when(facts.lockProposalTurn(MEMBER, null, proposal)).thenThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE)).thenReturn(CURRENT);

        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).contains(FaqTurnResult.NONE);

        verify(facts, times(2)).lockProposalTurn(MEMBER, null, proposal);
        verify(selections).select(CONVERSATION, SOURCE, QUESTION, PRODUCT);
        verify(facts).assessReadiness(MEMBER, null, proposal);
        verify(messages).storeCatalogAnswer(CURRENT, SOURCE, ANSWER.text(), ANSWER.sourceId(), ANSWER.evidenceHash());
        verify(streams).publishAfterCommit(ConversationStreamEvent.catalogAnswerCreated(CONVERSATION, 101L, 3, MessageStatus.COMPLETED, ANSWER.text()));
        verify(handoffs, never()).requestForAutomationFailure(any());
    }

    /** 마지막 확인 뒤 상담원이 받았으면 저장 · 이관 · 이벤트가 모두 없다. */
    @Test
    void turnLostBetweenTheLastCheckAndTheWriteChangesNothing() {
        stubAnswerableTurn();
        when(turns.lockCurrent(WRITE, MEMBER, null)).thenReturn(CURRENT, (Conversation) null);
        when(facts.lockProposalTurn(MEMBER, null, proposal)).thenReturn(null);

        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).contains(FaqTurnResult.NONE);

        verify(messages, never()).storeCatalogAnswer(any(), anyLong(), any(), any(), any());
        verifyNoInteractions(handoffs, streams);
    }

    /** 이관 트랜잭션이 실패하면 새 트랜잭션에서 턴을 다시 확인하고 고정 안내로 끝낸다. 예외 메시지는 로그에 남지 않는다. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void failedHandoffFallsBackToTheNotice(CapturedOutput output) {
        stubCurrentTurn();
        when(selections.select(CONVERSATION, SOURCE, QUESTION, PRODUCT)).thenReturn(Optional.empty());
        when(handoffs.requestForAutomationFailure(CURRENT)).thenThrow(new IllegalStateException("합성표식 " + QUESTION + PRODUCT));

        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).contains(NOTICE);

        verify(handoffs).requestForAutomationFailure(CURRENT);
        verify(turns, times(3)).lockCurrent(WRITE, MEMBER, null);
        verifyNoInteractions(streams);
        assertThat(output.getAll()).contains("Support catalog answer handoff unavailable. type=IllegalStateException")
            .doesNotContain("합성표식", QUESTION, Long.toString(PRODUCT));
    }

    @Test
    void failedNoticeAfterAFailedHandoffEndsQuietly() {
        stubCurrentTurn();
        when(turns.lockCurrent(WRITE, MEMBER, null)).thenReturn(CURRENT, CURRENT).thenThrow(new IllegalStateException("synthetic"));
        when(selections.select(CONVERSATION, SOURCE, QUESTION, PRODUCT)).thenReturn(Optional.empty());
        when(handoffs.requestForAutomationFailure(CURRENT)).thenThrow(new IllegalStateException("synthetic"));

        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).contains(FaqTurnResult.NONE);
        verify(turns, times(3)).lockCurrent(WRITE, MEMBER, null);
        verifyNoInteractions(streams);
    }

    /** 이관이 실패한 사이 상담원이 받았거나 새 메시지가 왔으면 안내도 하지 않는다. */
    @Test
    void turnLostAfterAFailedHandoffGetsNoNotice() {
        stubCurrentTurn();
        when(turns.lockCurrent(WRITE, MEMBER, null)).thenReturn(CURRENT, CURRENT, null);
        when(selections.select(CONVERSATION, SOURCE, QUESTION, PRODUCT)).thenReturn(Optional.empty());
        when(handoffs.requestForAutomationFailure(CURRENT)).thenThrow(new IllegalStateException("synthetic"));

        assertThat(facade(true).answer(MEMBER, null, WRITE, PRODUCT)).contains(FaqTurnResult.NONE);
        verify(handoffs).requestForAutomationFailure(CURRENT);
        verifyNoInteractions(streams);
    }

    private void stubCurrentTurn() {
        when(turns.lockCurrent(WRITE, MEMBER, null)).thenReturn(CURRENT);
        when(handoffs.acceptsAutomationFailure(CURRENT)).thenReturn(true);
        when(handoffs.requestForAutomationFailure(CURRENT)).thenReturn(WAITING);
    }

    private void stubAnswerableTurn() {
        stubCurrentTurn();
        var evidence = AiContent.toolResult(CALL.id(), "{}");
        when(selections.select(CONVERSATION, SOURCE, QUESTION, PRODUCT)).thenReturn(Optional.of(CALL));
        when(proposal.evidence()).thenReturn(evidence);
        when(facts.prepareProposal(MEMBER, null, WRITE, new ApprovedProduct(CONVERSATION, SOURCE, PRODUCT), CALL)).thenReturn(Optional.of(proposal));
        when(answers.render(evidence, ConversationLocale.KO)).thenReturn(Optional.of(ANSWER));
        when(facts.assessReadiness(MEMBER, null, proposal)).thenReturn(Readiness.READY);
        when(facts.lockProposalTurn(MEMBER, null, proposal)).thenReturn(CURRENT);
        when(messages.storeCatalogAnswer(CURRENT, SOURCE, ANSWER.text(), ANSWER.sourceId(), ANSWER.evidenceHash())).thenReturn(STORED);
    }

    private void assertHandedOffOnce() {
        verify(handoffs).requestForAutomationFailure(CURRENT);
        verify(streams).publishAfterCommit(ConversationStreamEvent.statusChanged(CONVERSATION, ConversationStatus.WAITING_AGENT, 2));
    }

    private ConversationCatalogAnswerTurnFacade facade(boolean decisionFailureHandoff) {
        return new ConversationCatalogAnswerTurnFacade(facts, turns, selections, answers, messages, mock(GuestSessionProcessor.class), handoffs, streams,
            new SupportFaqAnswerProperties(decisionFailureHandoff, null), mock(PlatformTransactionManager.class));
    }
}
