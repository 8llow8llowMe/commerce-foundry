package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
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
import com.commercefoundry.domainlayer.conversation.application.service.processor.AnswerTextSource;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.FaqAnswerStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.FaqDecisionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.MessageContentPolicy;
import com.commercefoundry.domainlayer.conversation.application.service.processor.PublishedFaqAnswerSource;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.domainlayer.guestsession.application.exception.GuestSessionErrorCode;
import com.commercefoundry.domainlayer.guestsession.application.exception.GuestSessionException;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeFaqEvidence;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.global.properties.SupportFaqAnswerProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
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

    /** 꺼져 있으면(기본) 추가 잠금 · 조회 · 이벤트가 없다. */
    @Test
    void streamingIsOffByDefaultAndAddsNoLockLookupOrEvent() {
        stubStreamedTurn("첫 문장. 둘째 문장.");

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE).answer().id()).isEqualTo(9L);

        // 준비 1 + 저장 1
        verify(messages, times(2)).lockForMember(CONVERSATION, MEMBER);
        verify(knowledge, times(2)).lockCurrentFaqBody(CANDIDATE.documentId(), CANDIDATE.revisionNumber(), KnowledgeLocale.KO, clock);
        verify(streams, times(1)).publishAfterCommit(any());
        verify(streams, never()).publishNow(any());
        assertThat(new SupportFaqAnswerProperties(null, null).streamEnabled()).isFalse();
    }

    @Test
    void checkedSentencesArePublishedBeforeTheAnswerIsStored() {
        String body = "첫 문장. 둘째 문장.";
        stubStreamedTurn(body);

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE).answer().content()).isEqualTo(body);

        InOrder order = inOrder(streams, messages);
        order.verify(streams).publishAfterCommit(ConversationStreamEvent.answerDelta(CONVERSATION, SOURCE, 2, 0, "첫 문장."));
        order.verify(streams).publishAfterCommit(ConversationStreamEvent.answerDelta(CONVERSATION, SOURCE, 2, 1, " 둘째 문장."));
        order.verify(messages).storeGroundedAi(any(), eq(SOURCE), eq(body), eq(CANDIDATE.documentId()), eq(CANDIDATE.revisionNumber()));
        order.verify(streams).publishAfterCommit(ConversationStreamEvent.faqAnswerCreated(CONVERSATION, 9L, 3, MessageStatus.COMPLETED, body));
        verify(streams, never()).publishNow(any());
        // 준비 1 + 문장 2 + 저장 1
        verify(messages, times(4)).lockForMember(CONVERSATION, MEMBER);
    }

    /** 첫 문장 뒤 상담원이 받거나 새 메시지가 오면 멈추고 거둔다. 저장도 같은 이유로 하지 않는다. */
    @ParameterizedTest
    @CsvSource({"HUMAN_ACTIVE, 2, 7", "WAITING_AGENT, 2, 6", "AI_ACTIVE, 3, 6"})
    void changedTurnStopsAndDiscardsWhatWasShown(ConversationStatus status, long lastSeq, long version) {
        stubStreamedTurn("첫 문장. 둘째 문장.");
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current, current, member(status, lastSeq, version));

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(FaqTurnResult.NONE);

        assertOnlyFirstSentenceShownAndDiscarded();
        verify(messages, never()).storeGroundedAi(any(), anyLong(), any(), anyLong(), anyInt());
    }

    @Test
    void withdrawnRevisionStopsAndDiscardsThenFallsBackToTheNotice() {
        String body = "첫 문장. 둘째 문장.";
        stubStreamedTurn(body);
        when(knowledge.lockCurrentFaqBody(CANDIDATE.documentId(), CANDIDATE.revisionNumber(), KnowledgeLocale.KO, clock))
            .thenReturn(Optional.of(body), Optional.of(body), Optional.empty());

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));

        assertOnlyFirstSentenceShownAndDiscarded();
    }

    /** 잠금 경합은 다시 시도하지 않고 멈춘다. 경합이 끝나 있으면 저장은 그대로 된다. */
    @Test
    void lockContentionStopsAndDiscardsButTheAnswerIsStillStored() {
        stubStreamedTurn("첫 문장. 둘째 문장.");
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current, current)
            .thenThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE)).thenReturn(current);

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE).answer().id()).isEqualTo(9L);

        InOrder order = inOrder(streams);
        order.verify(streams).publishAfterCommit(ConversationStreamEvent.answerDelta(CONVERSATION, SOURCE, 2, 0, "첫 문장."));
        order.verify(streams).publishNow(ConversationStreamEvent.answerDiscarded(CONVERSATION, SOURCE, 2));
        order.verify(streams).publishAfterCommit(argThat(event -> event.type() == ConversationStreamEvent.Type.FAQ_ANSWER_CREATED));
        order.verifyNoMoreInteractions();
    }

    /** 근거 밖 문장 · 원천 예외 — 어느 쪽이든 보낸 것을 거두고 승인된 본문은 그대로 저장한다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectedSentenceOrSourceFailureDiscardsAndStillStoresTheApprovedBody(boolean throwing) {
        stubStreamedTurn("첫 문장. 둘째 문장.");
        AnswerTextSource source = (evidence, sink) -> {
            assertThat(sink.test("첫 문장. ")).isTrue();
            if (throwing) {
                throw new IllegalStateException("synthetic");
            }
            assertThat(sink.test("근거에 없는 문장. 둘째 문장. ")).isFalse();
        };

        assertThat(streaming(source).answer(CONVERSATION, MEMBER, null, WRITE).answer().id()).isEqualTo(9L);

        verify(streams).publishAfterCommit(ConversationStreamEvent.answerDelta(CONVERSATION, SOURCE, 2, 0, "첫 문장."));
        verify(streams).publishNow(ConversationStreamEvent.answerDiscarded(CONVERSATION, SOURCE, 2));
        verify(streams, times(2)).publishAfterCommit(any());
    }

    @Test
    void nothingIsPublishedOrDiscardedWhenTheBodyFailsTheCheckOrTheFirstLockFails() {
        stubStreamedTurn("첫 문장. 무조건 환불됩니다.");
        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE).answer().id()).isEqualTo(9L);
        verify(messages, times(2)).lockForMember(CONVERSATION, MEMBER);

        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current)
            .thenThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE)).thenReturn(current);
        assertThat(streaming((evidence, sink) -> sink.test("첫 문장. ")).answer(CONVERSATION, MEMBER, null, WRITE).answer().id()).isEqualTo(9L);

        verify(streams, never()).publishAfterCommit(argThat(event -> event.type() == ConversationStreamEvent.Type.ANSWER_DELTA));
        verify(streams, never()).publishNow(any());
    }

    /** 다 흘린 뒤 저장이 거절되거나 실패해도 보낸 것을 거둔다. 폐기 전달이 실패해도 턴은 실패하지 않는다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unsavedAnswerIsDiscardedAfterAllSentencesWereShown(boolean throwing) {
        stubStreamedTurn("첫 문장. 둘째 문장.");
        if (throwing) {
            when(messages.findStoredAi(CONVERSATION, SOURCE)).thenThrow(new DataAccessResourceFailureException("synthetic"));
            doThrow(new IllegalStateException("synthetic")).when(streams).publishNow(any());
        } else {
            Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
            when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current, current, current, member(ConversationStatus.HUMAN_ACTIVE, 2, VERSION + 2));
        }

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE))
            .isEqualTo(throwing ? new FaqTurnResult(null, KO_NOTICE) : FaqTurnResult.NONE);

        verify(streams, times(2)).publishAfterCommit(argThat(event -> event.type() == ConversationStreamEvent.Type.ANSWER_DELTA));
        verify(streams, times(1)).publishNow(ConversationStreamEvent.answerDiscarded(CONVERSATION, SOURCE, 2));
    }

    @Test
    void sentencesBeyondTheLimitArriveOnlyWithTheStoredAnswer() {
        String body = IntStream.rangeClosed(1, 35).mapToObj(number -> "안내 항목 " + number).collect(Collectors.joining("\n"));
        stubStreamedTurn(body);

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE).answer().content()).isEqualTo(body);

        verify(streams, times(30)).publishAfterCommit(argThat(event -> event.type() == ConversationStreamEvent.Type.ANSWER_DELTA));
        verify(streams).publishAfterCommit(ConversationStreamEvent.answerDelta(CONVERSATION, SOURCE, 2, 29, "\n안내 항목 30"));
        verify(streams, never()).publishNow(any());
    }

    /** 문장을 멈춘 경합이 저장의 첫 시도까지 이어져도 승인된 답변을 놓치지 않는다. */
    @Test
    void contentionReachingTheFirstSaveAttemptIsRetried() {
        stubStreamedTurn("첫 문장. 둘째 문장.");
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        var busy = new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current, current).thenThrow(busy, busy).thenReturn(current);

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE).answer().id()).isEqualTo(9L);

        // 준비 1 + 문장 2(둘째 경합) + 저장 2(첫 시도 경합)
        verify(messages, times(5)).lockForMember(CONVERSATION, MEMBER);
        verify(streams).publishNow(ConversationStreamEvent.answerDiscarded(CONVERSATION, SOURCE, 2));
    }

    @Test
    void guestSessionContentionReachingTheFirstSaveAttemptIsRetried() {
        stubStreamedTurn("첫 문장. 둘째 문장.");
        var guest = new GuestSessionIdentity(55L, NOW.plusSeconds(3600));
        stubGuest(guest);
        var busy = new GuestSessionException(GuestSessionErrorCode.LOCK_UNAVAILABLE);
        when(guests.resolveForUpdate(GUEST_TOKEN)).thenReturn(guest, guest).thenThrow(busy, busy).thenReturn(guest);

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, null, GUEST_TOKEN, WRITE).answer().id()).isEqualTo(9L);

        verify(guests, times(5)).resolveForUpdate(GUEST_TOKEN);
        verify(streams).publishNow(ConversationStreamEvent.answerDiscarded(CONVERSATION, SOURCE, 2));
    }

    /** 경합이 아닌 비회원 세션 오류(만료 · 폐기)는 다시 시도하지 않는다. */
    @Test
    void lostGuestSessionIsNotRetried() {
        stubStreamedTurn("첫 문장. 둘째 문장.");
        var guest = new GuestSessionIdentity(55L, NOW.plusSeconds(3600));
        stubGuest(guest);
        var lost = Arrays.stream(GuestSessionErrorCode.values()).filter(code -> code != GuestSessionErrorCode.LOCK_UNAVAILABLE).findFirst().orElseThrow();
        when(guests.resolveForUpdate(GUEST_TOKEN)).thenReturn(guest).thenThrow(new GuestSessionException(lost));

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, null, GUEST_TOKEN, WRITE)).isEqualTo(FaqTurnResult.NONE);

        // 준비 1 + 문장 1 + 저장 1 + 고정 안내 1
        verify(guests, times(4)).resolveForUpdate(GUEST_TOKEN);
    }

    /** 꺼져 있으면 저장은 기존처럼 한 번만 시도한다. */
    @Test
    void saveIsNotRetriedWhenStreamingIsOff() {
        stubStreamedTurn("첫 문장.");
        Conversation current = member(ConversationStatus.AI_ACTIVE, 2, VERSION);
        when(messages.lockForMember(CONVERSATION, MEMBER)).thenReturn(current)
            .thenThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE)).thenReturn(current);

        assertThat(facade(true).answer(CONVERSATION, MEMBER, null, WRITE)).isEqualTo(new FaqTurnResult(null, KO_NOTICE));

        verify(messages, times(3)).lockForMember(CONVERSATION, MEMBER);
    }

    /** 판정 장애 이관도 문서대로 비회원 세션 경합을 다시 시도한다 — 여기서 놓치면 그 턴은 이관되지 않는다. */
    @Test
    void guestSessionContentionDuringTheDecisionFailureHandoffIsRetried() {
        stubStreamedTurn("첫 문장.");
        var guest = new GuestSessionIdentity(55L, NOW.plusSeconds(3600));
        Conversation current = stubGuest(guest);
        when(guests.resolveForUpdate(GUEST_TOKEN)).thenReturn(guest)
            .thenThrow(new GuestSessionException(GuestSessionErrorCode.LOCK_UNAVAILABLE)).thenReturn(guest);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic"));
        when(handoffs.acceptsAutomationFailure(current)).thenReturn(true);
        when(handoffs.requestForAutomationFailure(current)).thenReturn(
            new ConversationInfo(CONVERSATION, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.WAITING_AGENT, 2));

        assertThat(facade(true).answer(CONVERSATION, null, GUEST_TOKEN, WRITE)).isEqualTo(FaqTurnResult.NONE);

        verify(handoffs).requestForAutomationFailure(current);
        verify(decisions, times(1)).permitsAnswer(CONVERSATION, SOURCE, TITLE);
    }

    /** 발행이 막혀 시간을 다 쓰면 다음 문장을 시작하지 않고, 거두지 않은 채 저장으로 간다. */
    @Test
    void timeBudgetStopsWithoutDiscardAndTheAnswerIsStored() {
        stubStreamedTurn("첫 문장. 둘째 문장. 셋째 문장.");
        long budget = FaqAnswerStreamProcessor.TIME_BUDGET.toNanos();
        var now = new AtomicLong(Long.MAX_VALUE - 10); // 단조 시계는 넘칠 수 있다
        doAnswer(call -> now.addAndGet(budget / 2)).when(streams)
            .publishAfterCommit(argThat(event -> event != null && event.type() == ConversationStreamEvent.Type.ANSWER_DELTA));
        var processor = new FaqAnswerStreamProcessor(new PublishedFaqAnswerSource(), new MessageContentPolicy(), now::get);

        assertThat(facade(new SupportFaqAnswerProperties(true, true), processor).answer(CONVERSATION, MEMBER, null, WRITE).answer().id()).isEqualTo(9L);

        verify(streams, times(2)).publishAfterCommit(argThat(event -> event.type() == ConversationStreamEvent.Type.ANSWER_DELTA));
        verify(streams, never()).publishNow(any());
        // 준비 1 + 문장 2 + 저장 1
        verify(messages, times(4)).lockForMember(CONVERSATION, MEMBER);
    }

    /** 검사할 문장 수를 넘는 본문은 아예 먼저 보내지 않는다. */
    @Test
    void bodyWithTooManySentencesIsOnlyStored() {
        String body = "가\n".repeat(999).strip();
        stubStreamedTurn(body);

        assertThat(streaming(new PublishedFaqAnswerSource()).answer(CONVERSATION, MEMBER, null, WRITE).answer().content()).isEqualTo(body);

        verify(streams, times(1)).publishAfterCommit(any());
        verify(streams, never()).publishNow(any());
        verify(messages, times(2)).lockForMember(CONVERSATION, MEMBER);
    }

    private Conversation stubGuest(GuestSessionIdentity guest) {
        Conversation current = new Conversation(CONVERSATION, null, guest.id(), ConversationLocale.KO, ConversationChannel.WEB,
            ConversationStatus.AI_ACTIVE, 2, VERSION);
        when(messages.lockForGuest(CONVERSATION, guest)).thenReturn(current);
        return current;
    }

    private void assertOnlyFirstSentenceShownAndDiscarded() {
        InOrder order = inOrder(streams);
        order.verify(streams).publishAfterCommit(ConversationStreamEvent.answerDelta(CONVERSATION, SOURCE, 2, 0, "첫 문장."));
        order.verify(streams).publishNow(ConversationStreamEvent.answerDiscarded(CONVERSATION, SOURCE, 2));
        order.verifyNoMoreInteractions();
    }

    private void stubStreamedTurn(String body) {
        stubPreparedMemberTurn(member(ConversationStatus.AI_ACTIVE, 2, VERSION));
        when(knowledge.lockCurrentFaqBody(CANDIDATE.documentId(), CANDIDATE.revisionNumber(), KnowledgeLocale.KO, clock)).thenReturn(Optional.of(body));
        when(messages.canStoreGroundedAi(body)).thenReturn(true);
        when(decisions.permitsAnswer(CONVERSATION, SOURCE, TITLE)).thenReturn(true);
        when(messages.storeGroundedAi(any(), eq(SOURCE), eq(body), eq(CANDIDATE.documentId()), eq(CANDIDATE.revisionNumber())))
            .thenReturn(new Message(9L, CONVERSATION, 3, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, body, SOURCE,
                CANDIDATE.documentId(), CANDIDATE.revisionNumber()));
    }

    private ConversationFaqTurnFacade facade(boolean decisionFailureHandoff) {
        return facade(new SupportFaqAnswerProperties(decisionFailureHandoff, null), new PublishedFaqAnswerSource());
    }

    private ConversationFaqTurnFacade streaming(AnswerTextSource source) {
        return facade(new SupportFaqAnswerProperties(true, true), source);
    }

    private ConversationFaqTurnFacade facade(SupportFaqAnswerProperties properties, AnswerTextSource source) {
        return facade(properties, new FaqAnswerStreamProcessor(source, new MessageContentPolicy()));
    }

    private ConversationFaqTurnFacade facade(SupportFaqAnswerProperties properties, FaqAnswerStreamProcessor processor) {
        return new ConversationFaqTurnFacade(messages, decisions, guests, knowledge, handoffs, streams, processor, properties, clock, mock(PlatformTransactionManager.class));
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
