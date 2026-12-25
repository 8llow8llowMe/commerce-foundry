package com.commercefoundry;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.in.ws.ConversationStreamWebSocketHandler;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent.Type;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 답변을 먼저 흘리는 도중(#222) 상담원이 수락을 커밋하면 그 뒤 문장도 완성 답변도 나가지 않고, 이미 보인 문장은 거둔다 — 실제 행 잠금과 버전으로 본다. */
@SpringBootTest(classes = ConversationFaqFailureWebTest.FixtureApplication.class, properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=true", "support.faq-answer.stream-enabled=true", "ai.enabled=false",
    "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@MockitoBean(types = {SupportAssignmentEligibilityClient.class, SupportAiUsageMetricsClient.class, SupportAiFailureMetricsClient.class, SupportAiUsageClient.class,
    OwnedShipmentQueryPort.class})
class ConversationAnswerStreamFencePostgresTest {

    private static final long MEMBER = 21L;
    /** 회원의 열린 대화는 하나뿐이라 끊기지 않는 턴은 다른 회원으로 본다. */
    private static final long OTHER_MEMBER = 22L;
    private static final long ADMIN = 99L;
    private static final String TICKET = "T".repeat(43);
    private static final String QUESTION = "Is this fabric linen?";
    private static final String BODY = "It is a linen blend. Wash it in cold water. Dry it in the shade.";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private ConversationWebUseCase web;
    @Autowired private ConversationAdminUseCase admin;
    @Autowired private ConversationRepository conversations;
    @Autowired private MessageRepository messages;
    @Autowired private KnowledgeProcessor knowledge;
    @Autowired private ConversationStreamWebSocketHandler handler;
    @Autowired private JsonMapper json;
    @Autowired private Clock clock;
    @MockitoBean private FaqDecisionPort faqDecision;
    @MockitoBean private ConversationStreamTicketPort tickets;
    @MockitoBean private ConversationEventPublishPort publisher;

    @Test
    void agentAcceptanceBetweenSentencesStopsTheRestAndAnUninterruptedTurnStreamsThenCompletes() throws Exception {
        publishFaq();
        when(faqDecision.permitsAnswer(anyLong(), anyLong(), eq(QUESTION))).thenReturn(true);

        assertInterruptedTurn();
        assertUninterruptedTurn();
    }

    private void assertInterruptedTurn() throws Exception {
        long id = open(MEMBER);
        var frames = new CopyOnWriteArrayList<JsonNode>();
        WebSocketSession session = subscribe(id, MEMBER, frames);
        try (var agent = Executors.newSingleThreadExecutor()) {
            doAnswer(call -> {
                ConversationStreamEvent event = call.getArgument(0);
                handler.onEvent(event);
                if (event.type() == Type.ANSWER_DELTA && event.deltaIndex() == 0) {
                    // 첫 문장의 트랜잭션은 커밋돼 잠금이 풀렸다. 다음 문장 전에 다른 연결에서 이관과 수락이 커밋된다
                    agent.submit(() -> {
                        web.requestHandoff(id, MEMBER, null);
                        return admin.assign(id, ADMIN);
                    }).get(10, SECONDS);
                }
                return null;
            }).when(publisher).publish(any());

            var reply = web.appendWithFaq(id, MEMBER, null, UUID.randomUUID().toString(), QUESTION, true);

            assertThat(reply.faqAnswer()).isNull();
            assertThat(reply.faqNotice()).isNull();
            assertThat(conversations.findById(id).orElseThrow().getStatus()).isEqualTo(ConversationStatus.HUMAN_ACTIVE);
            assertThat(messages.findByConversationIdAndSourceCustomerMessageId(id, Long.parseLong(reply.id()))).isEmpty();
            assertThat(published(id)).extracting(ConversationStreamEvent::type).containsExactly(Type.MESSAGE_CREATED, Type.ANSWER_DELTA,
                Type.CONVERSATION_STATUS_CHANGED, Type.CONVERSATION_STATUS_CHANGED, Type.ANSWER_DISCARDED);
            assertThat(frames).extracting(frame -> frame.path("type").asString()).containsExactly("snapshot", "message.created", "answer.delta",
                "conversation.status.changed", "conversation.status.changed", "answer.discarded");
            assertThat(frames.get(2).path("sourceCustomerMessageId").asString()).isEqualTo(reply.id());
            assertThat(frames.get(2).path("text").asString()).isEqualTo("It is a linen blend.");
        } finally {
            handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        }
    }

    private void assertUninterruptedTurn() throws Exception {
        long id = open(OTHER_MEMBER);
        var frames = new CopyOnWriteArrayList<JsonNode>();
        WebSocketSession session = subscribe(id, OTHER_MEMBER, frames);
        doAnswer(call -> {
            handler.onEvent(call.getArgument(0));
            return null;
        }).when(publisher).publish(any());
        try {
            var reply = web.appendWithFaq(id, OTHER_MEMBER, null, UUID.randomUUID().toString(), QUESTION, true);

            assertThat(reply.faqAnswer().content()).isEqualTo(BODY);
            assertThat(frames).extracting(frame -> frame.path("type").asString())
                .containsExactly("snapshot", "message.created", "answer.delta", "answer.delta", "answer.delta", "message.created");
            assertThat(frames.get(2).path("text").asString() + frames.get(3).path("text").asString() + frames.get(4).path("text").asString()).isEqualTo(BODY);
            assertThat(frames.getLast().path("message").path("id").asString()).isEqualTo(reply.faqAnswer().id());
        } finally {
            handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        }
    }

    private List<ConversationStreamEvent> published(long id) {
        var capture = ArgumentCaptor.forClass(ConversationStreamEvent.class);
        verify(publisher, atLeast(1)).publish(capture.capture());
        return capture.getAllValues().stream().filter(event -> event.conversationId() == id).toList();
    }

    private long open(long memberId) {
        return Long.parseLong(web.open(memberId, null, new ConversationOpenCommand(ConversationLocale.EN)).id());
    }

    private WebSocketSession subscribe(long id, long memberId, List<JsonNode> frames) throws Exception {
        when(tickets.consume(TICKET)).thenReturn(Optional.of(ConversationStreamGrant.member(id, memberId)));
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(UUID.randomUUID().toString());
        when(session.getUri()).thenReturn(URI.create("/ws/v1/support?ticket=" + TICKET));
        doAnswer(call -> {
            frames.add(json.readTree(call.getArgument(0, TextMessage.class).getPayload()));
            return null;
        }).when(session).sendMessage(any());
        handler.afterConnectionEstablished(session);
        handler.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":0}"));
        return session;
    }

    private void publishFaq() {
        var now = clock.instant();
        var draft = knowledge.create(KnowledgeType.FAQ, KnowledgeLocale.EN,
            new KnowledgeRevision.Content(QUESTION, BODY, KnowledgeCategory.MATERIAL, now.minusSeconds(5), null));
        knowledge.approve(draft.documentId(), 1, draft.version(), ADMIN, now);
        knowledge.publish(draft.documentId(), 1, now);
    }
}
