package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.FaqTurnResult;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.FaqDecisionProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeFaqEvidence;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.global.properties.SupportFaqAnswerProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * FAQ 판정 AI 장애 이관(#471). 판정 호출 예외만 이관 사유이고, 같은 턴이 여전히 최신인 AI_ACTIVE 대화만 올린다.
 * 판정 거절 · 저장 단계 예외 · 설정 꺼짐 · 비회원 이관 불가 · 이관 실패는 모두 고정 안내로 떨어진다.
 */
class ConversationFaqTurnFacadeTest {

    private static final long CONVERSATION = 11L;
    private static final long MEMBER = 7L;
    private static final long SOURCE = 100L;
    private static final long VERSION = 5L;
    private static final String QUESTION = "면 소재는 무엇인가요?";
    private static final String TITLE = "면 소재 안내";
    private static final String BODY = "합성 소재 안내 본문";
    private static final String GUEST_TOKEN = "guest-token-placeholder";
    private static final String KEY = "12345678-1234-1234-1234-123456789abc";
    private static final String KO_NOTICE = "자동 답변을 확인하지 못했습니다. 상담 안내를 확인해 주세요.";
    private static final Instant NOW = Instant.parse("2026-11-03T00:00:00Z");
    private static final KnowledgeFaqEvidence CANDIDATE = new KnowledgeFaqEvidence(31L, 1, TITLE);
    private static final MessageAppendInfo WRITE = new MessageAppendInfo(
        new MessageInfo(SOURCE, CONVERSATION, 2, MessageAuthorType.CUSTOMER, MessageStatus.COMPLETED, QUESTION), true, VERSION, false);

    private final ConversationMessageProcessor messages = mock(ConversationMessageProcessor.class);
    private final FaqDecisionProcessor decisions = mock(FaqDecisionProcessor.class);
    private final GuestSessionProcessor guests = mock(GuestSessionProcessor.class);
    private final KnowledgeProcessor knowledge = mock(KnowledgeProcessor.class);
    private final ConversationHandoffProcessor handoffs = mock(ConversationHandoffProcessor.class);
    private final ConversationStreamProcessor streams = mock(ConversationStreamProcessor.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    /** 사용 한도 초과(BUDGET_EXCEEDED)만 빼고 모든 AI 사유와 AiException 이 아닌 예외는 이관 사유다. */
    @ParameterizedTest
    @EnumSource(value = AiException.Reason.class, names = "BUDGET_EXCEEDED", mode = EnumSource.Mode.EXCLUDE)
    void decisionFailureHandsOffTheCurrentMemberTurnAndPublishesTheStatus(AiException.Reason reason) {
        assertHandsOff(new AiException(reason, "synthetic"));
    }

    @Test
    void nonAiDecisionFailureAlsoHandsOff() {
        assertHandsOff(new IllegalStateException("synthetic"));
    }

    @Test
    void budgetExceededKeepsTheNoticeWithoutHandoff() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.BUDGET_EXCEEDED, "synthetic"));
        when(handoffs.acceptsAutomationFailure(any())).thenReturn(true);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        verify(handoffs, never()).acceptsAutomationFailure(any());
        verify(handoffs, never()).requestForAutomationFailure(any());
        verify(streams, never()).publishAfterCommit(any());
    }

    @Test
    void wrappedBudgetExceededIsStillRecognized() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE))
            .thenThrow(new IllegalStateException("wrapper", new AiException(AiException.Reason.BUDGET_EXCEEDED, "synthetic")));

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        verify(handoffs, never()).requestForAutomationFailure(any());
    }

    /** 민감 정보 원문이 있던 턴(#471)은 이관되지 않고 남아도(비회원 이관 꺼짐 등) 후보 조회 · 모델 판정 없이 고정 안내만 준다. */
    @Test
    void sensitiveTurnSkipsTheCandidateLookupAndTheModelDecision() {
        stubPreparedMemberTurn(member(ConversationStatus.AI_ACTIVE, 2, VERSION));
        var sensitive = new MessageAppendInfo(WRITE.message(), true, VERSION, true);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, sensitive)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        verify(knowledge, never()).exactFaq(any(), any(), any());
        verify(decisions, never()).permitsAnswer(anyLong(), anyLong(), any());
        verify(handoffs, never()).requestForAutomationFailure(any());
    }

    private void assertHandsOff(RuntimeException failure) {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(failure);
        when(handoffs.acceptsAutomationFailure(current)).thenReturn(true);
        var waiting = new ConversationInfo(CONVERSATION, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.WAITING_AGENT, 2);
        when(handoffs.requestForAutomationFailure(current)).thenReturn(waiting);

        FaqTurnResult result = facade(true).answer(CONVERSATION, MEMBER, null, WRITE);

        assertThat(result).isEqualTo(FaqTurnResult.NONE);
        verify(handoffs).requestForAutomationFailure(current);
        verify(streams).publishAfterCommit(ConversationStreamEvent.statusChanged(CONVERSATION, ConversationStatus.WAITING_AGENT, 2));
    }

    @Test
    void decisionFailureChangesNothingWhenANewerMessageArrivedDuringTheDecision() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        Conversation advanced = member(ConversationStatus.AI_ACTIVE, 3, VERSION + 1);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current, advanced);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic"));
        when(handoffs.acceptsAutomationFailure(any())).thenReturn(true);

        FaqTurnResult result = facade(true).answer(CONVERSATION, MEMBER, null, WRITE);

        assertThat(result).isEqualTo(FaqTurnResult.NONE);
        verify(handoffs, never()).requestForAutomationFailure(any());
        verify(streams, never()).publishAfterCommit(any());
    }

    @Test
    void decisionFailureChangesNothingWhenAnAgentAlreadyTookTheConversation() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current, member(ConversationStatus.HUMAN_ACTIVE, 2, VERSION + 2));
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic"));
        when(handoffs.acceptsAutomationFailure(any())).thenReturn(true);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(FaqTurnResult.NONE);
        verify(handoffs, never()).requestForAutomationFailure(any());
        verify(streams, never()).publishAfterCommit(any());
    }

    @Test
    void guestDecisionFailureKeepsTheNoticeWhenGuestHandoffIsNotAccepted() {
        var guest = new GuestSessionIdentity(55L, NOW.plusSeconds(3600));
        Conversation current = new Conversation(CONVERSATION, null, guest.id(), ConversationLocale.KO, ConversationChannel.WEB,
            ConversationStatus.AI_ACTIVE, 2, VERSION);
        when(guests.resolveForUpdate(GUEST_TOKEN)).thenReturn(guest);
        when(messages.lockForGuest(CONVERSATION, guest)).thenReturn(current);
        stubPreparedTurn(current, new Message(SOURCE, CONVERSATION, 2, MessageAuthorType.CUSTOMER, null, guest.id(), MessageStatus.COMPLETED,
            KEY, QUESTION));
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic"));
        when(handoffs.acceptsAutomationFailure(current)).thenReturn(false);

        FaqTurnResult result = facade(true).answer(CONVERSATION, null, GUEST_TOKEN, WRITE);

        assertThat(result).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        verify(handoffs, never()).requestForAutomationFailure(any());
        verify(streams, never()).publishAfterCommit(any());
    }

    @Test
    void disabledSettingKeepsTheLegacyNotice() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic"));

        assertThat(facade(false).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        verify(handoffs, never()).acceptsAutomationFailure(any());
        verify(handoffs, never()).requestForAutomationFailure(any());
    }

    @Test
    void declinedDecisionIsNotAFailureAndKeepsTheNotice() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenReturn(false);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        verify(handoffs, never()).requestForAutomationFailure(any());
    }

    /** 저장한 답변은 다른 탭 · 응답을 잃은 탭에도 실시간으로 간다(#222). */
    @Test
    void storedAnswerIsPublishedOnceAfterCommit() {
        stubPreparedMemberTurn(member(ConversationStatus.AI_ACTIVE, 2, VERSION));
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenReturn(true);
        when(messages.storeGroundedAi(any(), eq(SOURCE), eq(BODY), eq(CANDIDATE.documentId()), eq(CANDIDATE.revisionNumber())))
            .thenReturn(new Message(9L, CONVERSATION, 3, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, BODY, SOURCE,
                CANDIDATE.documentId(), CANDIDATE.revisionNumber()));

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE).answer().id()).isEqualTo(9L);
        verify(streams).publishAfterCommit(ConversationStreamEvent.faqAnswerCreated(CONVERSATION, 9L, 3, MessageStatus.COMPLETED, BODY));
    }

    /** 판정하는 동안 상담원이 받으면 답변을 저장하지도 내보내지도 않는다. */
    @Test
    void permittedAnswerIsNeitherStoredNorPublishedAfterAnAgentTookTheConversation() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current, member(ConversationStatus.HUMAN_ACTIVE, 2, VERSION + 2));
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenReturn(true);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(FaqTurnResult.NONE);
        verify(messages, never()).storeGroundedAi(any(), anyLong(), any(), anyLong(), anyInt());
        verify(streams, never()).publishAfterCommit(any());
    }

    @Test
    void storageFailureAfterAPermittedDecisionIsNotAnAiFailure() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenReturn(true);
        when(messages.findStoredAi(CONVERSATION, SOURCE)).thenThrow(new DataAccessResourceFailureException("synthetic"));
        when(handoffs.acceptsAutomationFailure(any())).thenReturn(true);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        verify(handoffs, never()).acceptsAutomationFailure(any());
        verify(handoffs, never()).requestForAutomationFailure(any());
    }

    @Test
    void failedHandoffFallsBackToTheNoticeWithoutFailingTheTurn() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic"));
        when(handoffs.acceptsAutomationFailure(current)).thenReturn(true);
        when(handoffs.requestForAutomationFailure(current)).thenThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE));

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        verify(streams, never()).publishAfterCommit(any());
    }

    /** 재전송 · 비회원 조회와 NOWAIT 잠금이 잠깐 겹쳐도 이관을 놓치지 않는다 — 판정은 다시 부르지 않는다. */
    @Test
    void briefLockContentionIsRetriedAndTheTurnIsHandedOff() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current)
            .thenThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE)).thenReturn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic"));
        when(handoffs.acceptsAutomationFailure(current)).thenReturn(true);
        var waiting = new ConversationInfo(CONVERSATION, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.WAITING_AGENT, 2);
        when(handoffs.requestForAutomationFailure(current)).thenReturn(waiting);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(FaqTurnResult.NONE);
        verify(messages, times(3)).lockForMember(CONVERSATION, MEMBER);
        verify(decisions, times(1)).permitsAnswer(CONVERSATION, SOURCE, TITLE);
        verify(handoffs).requestForAutomationFailure(current);
        verify(streams).publishAfterCommit(ConversationStreamEvent.statusChanged(CONVERSATION, ConversationStatus.WAITING_AGENT, 2));
    }

    @Test
    void lockContentionUpToTheLimitFallsBackToTheNotice() {
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        stubPreparedMemberTurn(current);
        var busy = new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current).thenThrow(busy, busy, busy).thenReturn(current);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic"));
        when(handoffs.acceptsAutomationFailure(current)).thenReturn(true);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));
        // 준비 1 + 이관 시도 3(상한) + 고정 안내 1
        verify(messages, times(5)).lockForMember(CONVERSATION, MEMBER);
        verify(handoffs, never()).requestForAutomationFailure(any());
        verify(streams, never()).publishAfterCommit(any());
    }

    private ConversationFaqTurnFacade facade(boolean decisionFailureHandoff) {
        return new ConversationFaqTurnFacade(messages, decisions, guests, knowledge, handoffs, streams,
            new SupportFaqAnswerProperties(decisionFailureHandoff), clock, mock(PlatformTransactionManager.class));
    }

    private void stubPreparedMemberTurn(Conversation current) {
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current);
        stubPreparedTurn(current, new Message(SOURCE, CONVERSATION, 2, MessageAuthorType.CUSTOMER, MEMBER, null, MessageStatus.COMPLETED,
            KEY, QUESTION));
    }

    private void stubPreparedTurn(Conversation current, Message source) {
        when(messages.findSource(any(), eq(SOURCE))).thenReturn(Optional.of(source));
        when(decisions.requiresHumanReview(QUESTION)).thenReturn(false);
        when(knowledge.exactFaq(QUESTION, KnowledgeLocale.KO, NOW)).thenReturn(Optional.of(CANDIDATE));
        when(knowledge.lockCurrentFaqBody(CANDIDATE.documentId(), CANDIDATE.revisionNumber(), KnowledgeLocale.KO, clock)).thenReturn(Optional.of(BODY));
        when(messages.canStoreGroundedAi(BODY)).thenReturn(true);
        when(messages.findStoredAi(anyLong(), anyLong())).thenReturn(Optional.empty());
    }

    private static Conversation member(ConversationStatus status, long lastSeq, long version) {
        return new Conversation(CONVERSATION, MEMBER, null, ConversationLocale.KO, ConversationChannel.WEB, status, lastSeq, version);
    }
}
