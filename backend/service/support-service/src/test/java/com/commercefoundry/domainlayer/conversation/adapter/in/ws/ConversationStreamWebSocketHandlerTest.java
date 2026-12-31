package com.commercefoundry.domainlayer.conversation.adapter.in.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationStreamUseCase;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamMemberDisconnect;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.global.properties.SupportStreamProperties;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ConversationStreamWebSocketHandlerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    private static final long CONVERSATION = 11L;
    private static final String TICKET = "T".repeat(43);
    private static final ConversationStreamGrant GRANT = ConversationStreamGrant.member(CONVERSATION, 7L);
    private static final String SUBSCRIBE = "{\"type\":\"subscribe\",\"afterSeq\":0}";
    /** 순번 1 고객 메시지(1001)의 답변 조각을 거두는 이벤트. */
    private static final ConversationStreamEvent DISCARDED = ConversationStreamEvent.answerDiscarded(CONVERSATION, 1001, 1);

    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    private final ConversationStreamUseCase useCase = mock(ConversationStreamUseCase.class);
    private ConversationStreamWebSocketHandler handler = handler(new SupportStreamProperties(null, null, null, null, null, null, null));

    @AfterEach
    void shutdown() {
        handler.destroy();
    }

    @Test
    void missingOrSpentTicketIsClosedAsPolicyViolationAndFrameLimitIsApplied() throws Exception {
        when(useCase.open(any())).thenReturn(Optional.empty());
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);

        handler.afterConnectionEstablished(session);

        verify(session).setTextMessageSizeLimit(4096);
        verify(session).close(CloseStatus.POLICY_VIOLATION);
        assertThat(handler.connectionCount()).isZero();

        WebSocketSession noQuery = session("s2", "/ws/v1/support");
        handler.afterConnectionEstablished(noQuery);
        verify(useCase).open(null);
        verify(noQuery).close(CloseStatus.POLICY_VIOLATION);
    }

    @Test
    void connectionsBeyondPerConversationCapAreClosedAsOverloaded() throws Exception {
        handler.destroy();
        handler = handler(new SupportStreamProperties(null, null, null, 1, null, null, null));
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));

        WebSocketSession first = session("s1", "/ws/v1/support?ticket=" + TICKET);
        WebSocketSession second = session("s2", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(first);
        handler.afterConnectionEstablished(second);

        verify(first, never()).close(any());
        verify(second).close(ConversationStreamWebSocketHandler.OVERLOADED);
        assertThat(ConversationStreamWebSocketHandler.OVERLOADED.getCode()).isEqualTo(1013);
        assertThat(handler.connectionCount()).isEqualTo(1);
    }

    @Test
    void eventsDuringSnapshotAreDeduplicatedAndLaterSequencesAreSentOnce() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 3)).thenAnswer(invocation -> {
            handler.onEvent(created(5));
            handler.onEvent(created(6));
            handler.onEvent(created(99, 6));
            return snapshot(message(4), message(5));
        });
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);

        verify(session, never()).sendMessage(any());

        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":3}"));
        handler.onEvent(created(6));
        handler.onEvent(created(6));
        handler.onEvent(ConversationStreamEvent.statusChanged(CONVERSATION, ConversationStatus.RESOLVED, 6));

        List<JsonNode> frames = sent(session);
        assertThat(frames).extracting(frame -> frame.path("type").asString())
            .containsExactly("snapshot", "message.created", "conversation.status.changed");
        assertThat(frames.get(0).path("messages")).hasSize(2);
        assertThat(frames.get(1).path("message").path("seq").asLong()).isEqualTo(6);
        assertThat(frames.get(1).path("message").path("id").isString()).isTrue();
        assertThat(frames.get(2).path("status").asString()).isEqualTo("RESOLVED");
    }

    @Test
    void aiEventsAreHiddenBeforeAndAfterSubscribeAndHumanSequenceGapsRecover() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenAnswer(invocation -> {
            handler.onEvent(ConversationStreamEvent.messageCreated(CONVERSATION, 1002, 2, MessageAuthorType.AI, MessageStatus.COMPLETED, "internal AI"));
            handler.onEvent(created(3));
            return snapshot(message(1));
        });
        when(useCase.snapshot(GRANT, 1)).thenReturn(snapshot(message(3)));
        var agent = new ConversationWebResponses.Message("1005", "11", 5, "AGENT", "COMPLETED", "agent reply");
        when(useCase.snapshot(GRANT, 3)).thenReturn(snapshot(agent));
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);

        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));
        handler.onEvent(ConversationStreamEvent.messageCreated(CONVERSATION, 1004, 4, MessageAuthorType.AI, MessageStatus.COMPLETED, "late AI"));
        handler.onEvent(ConversationStreamEvent.messageCreated(CONVERSATION, 1005, 5, MessageAuthorType.AGENT, MessageStatus.COMPLETED, "agent reply"));
        handler.onEvent(created(6));
        handler.onEvent(ConversationStreamEvent.statusChanged(CONVERSATION, ConversationStatus.HUMAN_ACTIVE, 6));

        List<JsonNode> frames = sent(session);
        assertThat(frames).extracting(frame -> frame.path("type").asString())
            .containsExactly("snapshot", "snapshot", "snapshot", "message.created", "conversation.status.changed");
        assertThat(frames.get(1).path("afterSeq").asLong()).isOne();
        assertThat(frames.get(1).path("messages")).extracting(node -> node.path("seq").asLong()).containsExactly(3L);
        assertThat(frames.get(2).path("afterSeq").asLong()).isEqualTo(3);
        assertThat(frames.get(2).path("messages").get(0).path("authorType").asString()).isEqualTo("AGENT");
        assertThat(frames.get(3).path("message").path("seq").asLong()).isEqualTo(6);
        assertThat(frames.toString()).doesNotContain("internal AI", "late AI", "1002", "1004");
    }

    @Test
    void shipmentAnswerIsDeliveredToMemberAndSkippedForGuestWithoutOpeningOtherAiMessages() throws Exception {
        String guestTicket = "G".repeat(43);
        var guestGrant = ConversationStreamGrant.guest(CONVERSATION, 8, NOW.plusSeconds(120));
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.open(guestTicket)).thenReturn(Optional.of(guestGrant));
        when(useCase.snapshot(GRANT, 0)).thenReturn(snapshot(message(1)));
        when(useCase.snapshot(guestGrant, 0)).thenReturn(snapshot(message(1)));
        WebSocketSession member = session("member", "/ws/v1/support?ticket=" + TICKET);
        WebSocketSession guest = session("guest", "/ws/v1/support?ticket=" + guestTicket);
        String subscribe = "{\"type\":\"subscribe\",\"afterSeq\":0}";
        handler.afterConnectionEstablished(member);
        handler.afterConnectionEstablished(guest);
        handler.handleMessage(member, new TextMessage(subscribe));
        handler.handleMessage(guest, new TextMessage(subscribe));

        var shipment = ConversationStreamEvent.shipmentAnswerCreated(CONVERSATION, 1002, 2, MessageStatus.COMPLETED, "Shipment in transit.");
        handler.onEvent(shipment);
        handler.onEvent(shipment);
        handler.onEvent(ConversationStreamEvent.messageCreated(CONVERSATION, 1003, 3, MessageAuthorType.AI, MessageStatus.COMPLETED, "internal AI"));

        List<JsonNode> frames = sent(member);
        assertThat(frames).extracting(frame -> frame.path("type").asString()).containsExactly("snapshot", "message.created");
        assertThat(frames.getLast().path("message").path("authorType").asString()).isEqualTo("AI");
        assertThat(frames.getLast().path("message").path("content").asString()).isEqualTo("Shipment in transit.");
        assertThat(sent(guest)).singleElement().satisfies(frame -> assertThat(frame.path("type").asString()).isEqualTo("snapshot"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void publicAnswerIsDeliveredOnceToMemberAndGuestAsAnOrdinaryMessageFrame(boolean catalog) throws Exception {
        String guestTicket = "G".repeat(43);
        var guestGrant = ConversationStreamGrant.guest(CONVERSATION, 8, NOW.plusSeconds(120));
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.open(guestTicket)).thenReturn(Optional.of(guestGrant));
        when(useCase.snapshot(GRANT, 0)).thenReturn(snapshot(message(1)));
        when(useCase.snapshot(guestGrant, 0)).thenReturn(snapshot(message(1)));
        WebSocketSession member = session("member", "/ws/v1/support?ticket=" + TICKET);
        WebSocketSession guest = session("guest", "/ws/v1/support?ticket=" + guestTicket);
        for (WebSocketSession session : List.of(member, guest)) {
            handler.afterConnectionEstablished(session);
            handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));
        }

        var answer = catalog ? ConversationStreamEvent.catalogAnswerCreated(CONVERSATION, 1002, 2, MessageStatus.COMPLETED, "Published guide.")
            : ConversationStreamEvent.faqAnswerCreated(CONVERSATION, 1002, 2, MessageStatus.COMPLETED, "Published guide.");
        handler.onEvent(answer);
        handler.onEvent(answer);

        for (WebSocketSession session : List.of(member, guest)) {
            List<JsonNode> frames = sent(session);
            assertThat(frames).extracting(frame -> frame.path("type").asString()).containsExactly("snapshot", "message.created");
            JsonNode message = frames.getLast().path("message");
            assertThat(message.path("id").asString()).isEqualTo("1002");
            assertThat(message.path("authorType").asString()).isEqualTo("AI");
            assertThat(message.path("content").asString()).isEqualTo("Published guide.");
        }
    }

    @Test
    void answerDeltasReachMemberAndGuestWithoutMovingTheCursorThenTheAnswerFollowsAsAnOrdinaryMessage() throws Exception {
        String guestTicket = "G".repeat(43);
        var guestGrant = ConversationStreamGrant.guest(CONVERSATION, 8, NOW.plusSeconds(120));
        when(useCase.open(guestTicket)).thenReturn(Optional.of(guestGrant));
        WebSocketSession guest = session("guest", "/ws/v1/support?ticket=" + guestTicket);
        when(useCase.snapshot(guestGrant, 0)).thenReturn(aiSnapshot(message(1)));
        WebSocketSession member = subscribedToAi();
        handler.afterConnectionEstablished(guest);
        handler.handleMessage(guest, new TextMessage(SUBSCRIBE));

        handler.onEvent(delta(0, "First."));
        handler.onEvent(delta(1, "\nSecond: 2."));
        handler.onEvent(ConversationStreamEvent.faqAnswerCreated(CONVERSATION, 1002, 2, MessageStatus.COMPLETED, "First.\nSecond: 2."));
        handler.onEvent(delta(2, "late"));
        handler.onEvent(delta(0, "late"));
        handler.onEvent(DISCARDED);

        for (WebSocketSession session : List.of(member, guest)) {
            List<JsonNode> frames = sent(session);
            assertThat(frames).extracting(frame -> frame.path("type").asString())
                .containsExactly("snapshot", "answer.delta", "answer.delta", "message.created");
            assertThat(frames.get(1)).isEqualTo(JSON.readTree(
                "{\"type\":\"answer.delta\",\"conversationId\":\"11\",\"sourceCustomerMessageId\":\"1001\",\"index\":0,\"text\":\"First.\"}"));
            assertThat(frames.get(2).path("index").asInt()).isOne();
            assertThat(frames.get(2).path("text").asString()).isEqualTo("\nSecond: 2.");
        }
        // 빈틈 복구 조회가 없다 — 구독 때 한 번씩뿐이다
        verify(useCase, times(2)).snapshot(any(), anyLong());
    }

    @Test
    void deltasBeforeSubscribeAndDuringSnapshotAreDroppedNotQueued() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenAnswer(invocation -> {
            handler.onEvent(delta(0, "during"));
            return aiSnapshot(message(1));
        });
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);
        handler.onEvent(delta(0, "before"));
        handler.handleMessage(session, new TextMessage(SUBSCRIBE));

        handler.onEvent(delta(1, "앞을 놓친 조각"));
        handler.onEvent(DISCARDED);

        assertThat(sent(session)).extracting(frame -> frame.path("type").asString()).containsExactly("snapshot");
    }

    /** 다른 인스턴스의 조각이 상태 이벤트보다 늦게 와도 상담원이 받은 화면에는 끼지 않는다. 이미 보인 조각은 거둔다. */
    @ParameterizedTest
    @EnumSource(value = ConversationStatus.class, names = "AI_ACTIVE", mode = EnumSource.Mode.EXCLUDE)
    void deltasStopOnceAStatusOtherThanAiActiveWasSentUntilAiIsActiveAgain(ConversationStatus status) throws Exception {
        WebSocketSession session = subscribedToAi();
        handler.onEvent(delta(0, "First."));
        handler.onEvent(ConversationStreamEvent.statusChanged(CONVERSATION, status, 1));
        handler.onEvent(delta(1, "late"));
        handler.onEvent(DISCARDED);
        handler.onEvent(DISCARDED);
        handler.onEvent(ConversationStreamEvent.statusChanged(CONVERSATION, ConversationStatus.AI_ACTIVE, 1));
        handler.onEvent(created(2));
        handler.onEvent(ConversationStreamEvent.answerDelta(CONVERSATION, 1002, 2, 0, "Next."));

        assertThat(sent(session)).extracting(frame -> frame.path("type").asString()).containsExactly("snapshot", "answer.delta",
            "conversation.status.changed", "answer.discarded", "conversation.status.changed", "message.created", "answer.delta");
        assertThat(sent(session).get(3)).isEqualTo(JSON.readTree(
            "{\"type\":\"answer.discarded\",\"conversationId\":\"11\",\"sourceCustomerMessageId\":\"1001\"}"));
    }

    @Test
    void snapshotOfAConversationWithAnAgentBlocksDeltas() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenReturn(snapshot(message(1)));
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);
        handler.handleMessage(session, new TextMessage(SUBSCRIBE));

        handler.onEvent(delta(0, "late"));
        handler.onEvent(DISCARDED);

        assertThat(sent(session)).hasSize(1);
    }

    /** 순서가 뒤바뀌거나 빠진 조각, 거둔 뒤 온 조각, 새 메시지를 보낸 뒤 온 조각은 보내지 않고 빈틈 복구도 일으키지 않는다. */
    @Test
    void deltasOutOfOrderAfterDiscardOrForAnotherSourceAreDropped() throws Exception {
        WebSocketSession session = subscribedToAi();
        handler.onEvent(ConversationStreamEvent.answerDelta(CONVERSATION, 1009, 9, 0, "아직 받지 못한 메시지의 답변"));
        handler.onEvent(delta(1, "첫 조각보다 먼저"));
        handler.onEvent(delta(0, "First."));
        handler.onEvent(delta(2, "하나 빠짐"));
        handler.onEvent(delta(0, "반복"));
        handler.onEvent(DISCARDED);
        handler.onEvent(delta(0, "거둔 뒤"));
        handler.onEvent(created(2));
        handler.onEvent(delta(1, "새 메시지 뒤"));

        assertThat(sent(session)).extracting(frame -> frame.path("type").asString())
            .containsExactly("snapshot", "answer.delta", "answer.discarded", "message.created");
        verify(useCase, times(1)).snapshot(any(), anyLong());
    }

    @Test
    void resubscribeReplacesCursorAndPingAnswersPong() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenReturn(new ConversationWebResponses.StreamSnapshot(
            new ConversationWebResponses.Detail("11", "KO", "WEB", "HUMAN_ACTIVE", 0, null), List.of(), false));
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);

        handler.handleMessage(session, new TextMessage("{\"type\":\"ping\"}"));
        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));
        handler.onEvent(created(1));

        assertThat(sent(session)).extracting(frame -> frame.path("type").asString()).containsExactly("pong", "snapshot", "message.created");
    }

    @Test
    void malformedFramesCloseWithBadData() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        for (String payload : new String[] {"not json", "{\"type\":\"send\",\"content\":\"x\"}", "{\"type\":\"subscribe\",\"afterSeq\":-1}",
            "{\"type\":\"subscribe\",\"afterSeq\":\"3\"}", "{\"type\":\"subscribe\"}"}) {
            WebSocketSession session = session("s-" + payload.hashCode(), "/ws/v1/support?ticket=" + TICKET);
            handler.afterConnectionEstablished(session);
            handler.handleMessage(session, new TextMessage(payload));
            verify(session).close(CloseStatus.BAD_DATA);
            handler.afterConnectionClosed(session, CloseStatus.BAD_DATA);
        }
        verify(useCase, never()).snapshot(any(), anyLong());
        assertThat(handler.connectionCount()).isZero();
    }

    @Test
    void seqGapIsFilledFromDatabaseInOrderBeforeLaterEvents() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenReturn(snapshot(), snapshot(message(1), message(2), message(3)));
        when(useCase.snapshot(GRANT, 3)).thenReturn(snapshot(message(4), message(5)));
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);
        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));

        handler.onEvent(created(3)); // 1 · 2 가 다른 인스턴스에서 아직 안 왔다
        handler.onEvent(created(2)); // 늦게 온 것 — 이미 메웠다
        handler.onEvent(ConversationStreamEvent.statusChanged(CONVERSATION, ConversationStatus.RESOLVED, 5)); // 4 · 5 는 pub/sub 에서 빠졌다
        handler.onEvent(created(6));

        List<JsonNode> frames = sent(session);
        assertThat(frames).extracting(frame -> frame.path("type").asString())
            .containsExactly("snapshot", "snapshot", "snapshot", "conversation.status.changed", "message.created");
        assertThat(frames.get(1).path("afterSeq").asLong()).isZero();
        assertThat(frames.get(1).path("messages")).extracting(node -> node.path("seq").asLong()).containsExactly(1L, 2L, 3L);
        assertThat(frames.get(2).path("afterSeq").asLong()).isEqualTo(3);
        assertThat(frames.get(2).path("messages")).extracting(node -> node.path("seq").asLong()).containsExactly(4L, 5L);
        assertThat(frames.get(4).path("message").path("seq").asLong()).isEqualTo(6);
    }

    @Test
    void truncatedGapRecoveryHoldsBackTheEventSoOrderIsNotInverted() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenReturn(snapshot(),
            new ConversationWebResponses.StreamSnapshot(detail(900), List.of(message(1), message(2)), true));
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);
        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));

        handler.onEvent(created(900));

        List<JsonNode> frames = sent(session);
        assertThat(frames).extracting(frame -> frame.path("type").asString()).containsExactly("snapshot", "snapshot");
        assertThat(frames.get(1).path("truncated").asBoolean()).isTrue();
    }

    @Test
    void overflowingEventsDuringReplayClosesForReconnectInsteadOfSilentlyLosingTheTail() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenAnswer(invocation -> {
            for (int delivery = 0; delivery < 1_000; delivery++) {
                handler.onEvent(created(1));
            }
            handler.onEvent(created(2));
            return snapshot(message(1));
        }).thenReturn(snapshot(message(1), message(2)));
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);

        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));

        verify(session).close(CloseStatus.SESSION_NOT_RELIABLE);
        verify(session, never()).sendMessage(any());
        assertThat(handler.connectionCount()).isZero();

        String freshTicket = "R".repeat(43);
        when(useCase.open(freshTicket)).thenReturn(Optional.of(GRANT));
        WebSocketSession reconnected = session("s2", "/ws/v1/support?ticket=" + freshTicket);
        handler.afterConnectionEstablished(reconnected);
        handler.handleMessage(reconnected, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));
        handler.onEvent(created(1));
        handler.onEvent(created(2));

        List<JsonNode> frames = sent(reconnected);
        assertThat(frames).hasSize(1);
        assertThat(frames.getFirst().path("messages")).extracting(node -> node.path("seq").asLong()).containsExactly(1L, 2L);
    }

    @Test
    void ownershipLostAfterTicketClosesOnSubscribe() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenThrow(new ConversationException(ConversationErrorCode.NOT_FOUND));
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);

        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));

        verify(session).close(CloseStatus.POLICY_VIOLATION);
        verify(session, never()).sendMessage(any());
        assertThat(handler.connectionCount()).isZero();
    }

    @Test
    void deniedGuestCatchUpClosesTheConnectionBeforeAnyMoreMessagesAreSent() throws Exception {
        ConversationStreamGrant guest = ConversationStreamGrant.guest(CONVERSATION, 55L, NOW.plusSeconds(120));
        when(useCase.open(TICKET)).thenReturn(Optional.of(guest));
        when(useCase.snapshot(guest, 1)).thenReturn(snapshot(message(2)));
        when(useCase.snapshot(guest, 2)).thenThrow(new ConversationException(ConversationErrorCode.NOT_FOUND));
        WebSocketSession session = session("guest", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);
        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":1}"));

        handler.onEvent(created(4));
        handler.onEvent(created(3));

        verify(session).close(CloseStatus.POLICY_VIOLATION);
        assertThat(sent(session)).extracting(frame -> frame.path("type").asString()).containsExactly("snapshot");
        assertThat(handler.connectionCount()).isZero();
    }

    @Test
    void withdrawnMemberLosesEveryConnectionWhileOthersStay() throws Exception {
        WebSocketSession first = connect("s1", GRANT);
        WebSocketSession otherConversation = connect("s2", ConversationStreamGrant.member(CONVERSATION + 1, 7L));
        WebSocketSession otherMember = connect("s3", ConversationStreamGrant.member(CONVERSATION, 8L));
        WebSocketSession sameNumberGuest = connect("s4", ConversationStreamGrant.guest(CONVERSATION, 7L, NOW.plusSeconds(120)));

        handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(7L));

        verify(first, timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);
        verify(otherConversation, timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);
        // 닫기 스레드는 하나라 뒤에 맡긴 닫기가 끝났으면 앞의 신호가 맡긴 닫기도 모두 끝났다
        verify(connect("s5", GRANT), timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);
        verify(otherMember, never()).close(any());
        verify(sameNumberGuest, never()).close(any());
        await().atMost(Duration.ofSeconds(2)).until(() -> handler.connectionCount() == 2);
    }

    /** 신호 전에 발급한 티켓은 수명 동안 쓸 수 있다 — 그동안 붙는 연결만 끊고, 다른 회원은 막지 않는다. */
    @Test
    void connectionsOpenedWithATicketIssuedBeforeTheSignalAreClosedUntilTicketsExpire() throws Exception {
        handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(7L));
        WebSocketSession other = connect("other", ConversationStreamGrant.member(CONVERSATION, 8L));

        now.set(NOW.plusSeconds(64));
        verify(connect("within", GRANT), timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);

        now.set(NOW.plusSeconds(65));
        WebSocketSession later = connect("later", GRANT);
        handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(9L));
        verify(connect("marker", ConversationStreamGrant.member(CONVERSATION, 9L)), timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);
        verify(later, never()).close(any());
        verify(other, never()).close(any());
    }

    /** 티켓을 쓴 뒤 등록하기 전에 신호가 지나가면 훑기에 걸리지 않는다 — 등록한 뒤 표시를 보고 닫아야 한다. */
    @Test
    void signalBetweenTicketUseAndRegistrationStillClosesTheConnection() throws Exception {
        when(useCase.open(TICKET)).thenAnswer(invocation -> {
            handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(7L));
            return Optional.of(GRANT);
        });
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);

        handler.afterConnectionEstablished(session);

        verify(session, timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);
        await().atMost(Duration.ofSeconds(2)).until(() -> handler.connectionCount() == 0);
    }

    @Test
    void expiredWithdrawalMarksAreRemovedByTheNextSignal() {
        for (long member = 1; member <= 50; member++) {
            handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(member));
        }
        assertThat(handler.withdrawnMarkCount()).isEqualTo(50);

        now.set(NOW.plusSeconds(65));
        handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(51L));

        assertThat(handler.withdrawnMarkCount()).isEqualTo(1);
    }

    /** 신호를 받은 스레드(Kafka · Redis 리스너)는 느린 소켓을 기다리지 않고, 종료 중이면 조용히 끝난다. */
    @Test
    void withdrawalClosesOffTheSignalThreadAndIsIgnoredAfterShutdown() throws Exception {
        AtomicReference<Thread> closedBy = new AtomicReference<>();
        WebSocketSession session = connect("s1", GRANT);
        doAnswer(invocation -> {
            closedBy.set(Thread.currentThread());
            return null;
        }).when(session).close(any());

        handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(7L));

        verify(session, timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);
        await().atMost(Duration.ofSeconds(2)).until(() -> closedBy.get() != null);
        assertThat(closedBy.get()).isNotSameAs(Thread.currentThread());

        connect("s2", ConversationStreamGrant.member(CONVERSATION, 8L));
        handler.destroy();
        assertThatCode(() -> handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(8L))).doesNotThrowAnyException();
    }

    /** 앞 소켓의 닫기가 막혀 있어도 뒤 연결은 신호를 받은 즉시 목록에서 빠져 이벤트를 더 받지 않는다. */
    @Test
    void withdrawnConnectionsLeaveTheRegistryBeforeTheirSocketsClose() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        WebSocketSession slow = connect("slow", ConversationStreamGrant.member(CONVERSATION + 1, 8L));
        doAnswer(invocation -> release.await(5, TimeUnit.SECONDS)).when(slow).close(any());
        WebSocketSession session = connect("s1", GRANT);
        try {
            handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(8L));
            verify(slow, timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);

            handler.onMemberDisconnect(new ConversationStreamMemberDisconnect(7L));

            assertThat(handler.connectionCount()).isZero();
            verify(session, never()).close(any());
        } finally {
            release.countDown();
        }
        verify(session, timeout(2_000)).close(CloseStatus.POLICY_VIOLATION);
    }

    private WebSocketSession connect(String id, ConversationStreamGrant grant) throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(grant));
        WebSocketSession session = session(id, "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);
        return session;
    }

    private ConversationStreamWebSocketHandler handler(SupportStreamProperties properties) {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> now.get());
        return new ConversationStreamWebSocketHandler(useCase, JSON, properties, clock);
    }

    private static WebSocketSession session(String id, String path) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.getUri()).thenReturn(URI.create("ws://localhost" + path));
        when(session.isOpen()).thenReturn(true);
        return session;
    }

    private static List<JsonNode> sent(WebSocketSession session) throws Exception {
        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, atLeast(1)).sendMessage(captor.capture());
        return captor.getAllValues().stream().map(message -> JSON.readTree(message.getPayload())).toList();
    }

    /** 고객 메시지 하나(순번 1)까지 본 AI_ACTIVE 연결. */
    private WebSocketSession subscribedToAi() throws Exception {
        when(useCase.open(TICKET)).thenReturn(Optional.of(GRANT));
        when(useCase.snapshot(GRANT, 0)).thenReturn(aiSnapshot(message(1)));
        WebSocketSession session = session("s1", "/ws/v1/support?ticket=" + TICKET);
        handler.afterConnectionEstablished(session);
        handler.handleMessage(session, new TextMessage(SUBSCRIBE));
        return session;
    }

    private static ConversationStreamEvent delta(int index, String sentence) {
        return ConversationStreamEvent.answerDelta(CONVERSATION, 1001, 1, index, sentence);
    }

    private static ConversationWebResponses.StreamSnapshot aiSnapshot(ConversationWebResponses.Message... messages) {
        return new ConversationWebResponses.StreamSnapshot(
            new ConversationWebResponses.Detail("11", "KO", "WEB", "AI_ACTIVE", messages[messages.length - 1].seq(), null), List.of(messages), false);
    }

    private static ConversationWebResponses.StreamSnapshot snapshot(ConversationWebResponses.Message... messages) {
        return new ConversationWebResponses.StreamSnapshot(detail(messages.length == 0 ? 0 : messages[messages.length - 1].seq()), List.of(messages), false);
    }

    private static ConversationWebResponses.Detail detail(long lastSeq) {
        return new ConversationWebResponses.Detail("11", "KO", "WEB", "HUMAN_ACTIVE", lastSeq, null);
    }

    private static ConversationWebResponses.Message message(long seq) {
        return new ConversationWebResponses.Message(String.valueOf(1000 + seq), "11", seq, "CUSTOMER", "COMPLETED", "m" + seq);
    }

    private static ConversationStreamEvent created(long seq) {
        return created(CONVERSATION, seq);
    }

    private static ConversationStreamEvent created(long conversationId, long seq) {
        return ConversationStreamEvent.messageCreated(conversationId, 1000 + seq, seq, MessageAuthorType.CUSTOMER, MessageStatus.COMPLETED, "m" + seq);
    }
}
