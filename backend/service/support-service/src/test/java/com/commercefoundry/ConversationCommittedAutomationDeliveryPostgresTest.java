package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType.ADMIN;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType.SYSTEM;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.ASSIGNED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.HANDOFF_REQUESTED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason.AI_FAILURE;
import static com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.AGENT;
import static com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.AI;
import static com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.CUSTOMER;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.conversation.adapter.in.ws.ConversationStreamWebSocketHandler;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.OrderStage;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.ShipmentState;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationDailyQualityObservationTestSupport;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.shipment-answer.enabled=true",
    "support.ai.enabled=false", "ai.enabled=false", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(ConversationDailyQualityObservationTestSupport.class)
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationCommittedAutomationDeliveryPostgresTest {

    private static final long OWNER = TestTokens.MEMBER_ID + 201;
    private static final long OTHER_MEMBER = OWNER + 1;
    private static final long AGENT_MEMBER = OWNER + 2;
    private static final long ORDER = 4_611_686_018_427_387_904L;
    private static final String QUESTION = "Track order " + ORDER;
    private static final String MASKED_QUESTION = "Track order [CARD]";
    private static final String SHIPMENT_ANSWER = "The confirmed shipment status is in transit.";
    private static final String AGENT_REPLY = "I can help with your delivery.";
    private static final String CUSTOMER_PATH = "/api/v1/support/conversations";
    private static final String ADMIN_PATH = "/api/v1/admin/support/conversations";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private ConversationStreamWebSocketHandler stream;
    @Autowired private ApplicationEventPublisher events;
    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationEventRepository conversationEvents;
    @Autowired private MessageRepository messages;
    @Autowired private ConversationDailyQualityObservationTestSupport dailyQuality;
    @MockitoBean private OwnedShipmentQueryPort shipments;
    @MockitoBean private ConversationStreamTicketPort tickets;
    @MockitoBean private ConversationEventPublishPort publisher;

    private final List<WebSocketSession> sessions = new ArrayList<>();

    @AfterEach
    void closeStreams() {
        sessions.forEach(session -> stream.afterConnectionClosed(session, CloseStatus.NORMAL));
    }

    @Test
    void recoversCommittedShipmentInSequenceWhenAgentAcceptanceOvertakesPublication() throws Exception {
        var publicationEntered = new CountDownLatch(1);
        var releasePublication = new CountDownLatch(1);
        forwardStreamEvents(publicationEntered, releasePublication);
        useInMemoryTickets();
        when(shipments.findOrder(ORDER, OWNER)).thenReturn(Optional.of(OrderStage.SHIPPING));
        when(shipments.findShipment(ORDER, OWNER)).thenReturn(Optional.of(ShipmentState.IN_TRANSIT));

        String owner = bearer(OWNER, MemberRole.CUSTOMER);
        String agent = bearer(AGENT_MEMBER, MemberRole.MANAGER);
        long id = Long.parseLong(body(mvc.perform(post(CUSTOMER_PATH).header("Authorization", owner)
            .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"EN\"}"))).path("id").asString());
        var live = subscribe(id, owner, 0);
        assertSnapshot(live.getFirst(), 0, AI_ACTIVE.name(), 0, List.of());

        String sourceKey = UUID.randomUUID().toString();
        MessageEntity source;
        MessageEntity shipment;
        JsonNode reply;
        List<JsonNode> reconnected;
        try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
            var original = requests.submit(() -> send(CUSTOMER_PATH, id, owner, sourceKey, QUESTION));
            try {
                assertThat(publicationEntered.await(10, SECONDS)).as("배송 이벤트가 커밋 뒤 발행 지점에 도달한다").isTrue();
                source = messages.findByConversationIdAndClientMessageId(id, sourceKey).orElseThrow();
                shipment = messages.findByConversationIdAndSourceCustomerMessageId(id, source.getId()).orElseThrow();
                assertThat(source.getSeq()).isOne();
                assertThat(shipment.getSeq()).isEqualTo(2);
                assertThat(shipment.getAuthorType()).isEqualTo(AI);
                assertThat(shipment.isShipmentAnswer()).isTrue();
                assertThat(shipment.getContent()).isEqualTo(SHIPMENT_ANSWER);
                assertThat(conversations.findById(id).orElseThrow().getStatus()).isEqualTo(AI_ACTIVE);

                var receiptDay = source.getCreatedAt().atZone(ZoneId.of("Asia/Seoul")).toLocalDate();
                var observation = dailyQuality.read(receiptDay, shipment.getCreatedAt().plusNanos(1), 1).aiFirstResponse();
                assertThat(observation.measuredCount()).isOne();
                assertThat(observation.totalResponseMicros())
                    .isEqualTo(BigInteger.valueOf(ChronoUnit.MICROS.between(source.getCreatedAt(), shipment.getCreatedAt())));
                verify(publisher).publish(ConversationStreamEvent.shipmentAnswerCreated(id, shipment.getId(), 2, shipment.getStatus(), SHIPMENT_ANSWER));

                var initialHistory = history(id, owner, 0);
                var sourceMessage = initialHistory.path("messages").path(0);
                var shipmentMessage = initialHistory.path("messages").path(1);
                assertMessage(sourceMessage, source.getId(), 1, CUSTOMER.name(), MASKED_QUESTION);
                assertMessage(shipmentMessage, shipment.getId(), 2, AI.name(), SHIPMENT_ANSWER);
                assertThat(initialHistory.path("messages").size()).isEqualTo(2);
                assertThat(live).hasSize(2);
                assertCreated(live.get(1), sourceMessage);

                reply = requests.submit(() -> acceptAndReply(id, owner, agent)).get(10, SECONDS);
                var accepted = conversations.findById(id).orElseThrow();
                assertThat(accepted.getStatus()).isEqualTo(HUMAN_ACTIVE);
                assertThat(accepted.getAssigneeMemberId()).isEqualTo(AGENT_MEMBER);
                assertThat(accepted.getLastSeq()).isEqualTo(3);
                verify(publisher).publish(ConversationStreamEvent.statusChanged(id, WAITING_AGENT, 2));
                verify(publisher).publish(ConversationStreamEvent.statusChanged(id, HUMAN_ACTIVE, 2));

                var replay = history(id, owner, 1);
                var replyMessage = replay.path("messages").path(1);
                assertThat(replay.path("messages").path(0)).isEqualTo(shipmentMessage);
                assertMessage(replyMessage, reply.path("id").asLong(), 3, AGENT.name(), AGENT_REPLY);
                assertThat(replay.path("messages").size()).isEqualTo(2);
                assertThat(replay.path("nextCursor").asLong()).isEqualTo(3);
                assertThat(replay.path("lastSeq").asLong()).isEqualTo(3);

                assertThat(live.size()).isIn(4, 5);
                assertSnapshot(live.get(2), 1, HUMAN_ACTIVE.name(), 2, List.of(shipmentMessage));
                if (live.size() == 5) {
                    var acceptedFrame = live.get(3);
                    assertThat(acceptedFrame.path("type").asString()).isEqualTo("conversation.status.changed");
                    assertThat(acceptedFrame.path("conversationId").asString()).isEqualTo(Long.toString(id));
                    assertThat(acceptedFrame.path("status").asString()).isEqualTo(HUMAN_ACTIVE.name());
                    assertThat(acceptedFrame.path("lastSeq").asLong()).isEqualTo(2);
                }
                assertCreated(live.getLast(), replyMessage);

                reconnected = subscribe(id, owner, 1);
                assertThat(reconnected).hasSize(1);
                assertSnapshot(reconnected.getFirst(), 1, HUMAN_ACTIVE.name(), 3, List.of(shipmentMessage, replyMessage));
                assertOtherMemberCannotReadOrSubscribe(id);

                var liveBeforeLateDelivery = List.copyOf(live);
                var reconnectBeforeLateDelivery = List.copyOf(reconnected);
                assertThat(original.isDone()).as("최초 메시지 응답은 아직 배송 이벤트 발행을 기다린다").isFalse();
                releasePublication.countDown();
                assertMessage(original.get(10, SECONDS), source.getId(), 1, CUSTOMER.name(), MASKED_QUESTION);
                assertThat(live).containsExactlyElementsOf(liveBeforeLateDelivery);
                assertThat(reconnected).containsExactlyElementsOf(reconnectBeforeLateDelivery);
                assertThat(history(id, owner, 1)).isEqualTo(replay);
            } finally {
                releasePublication.countDown();
            }
        }

        int liveBeforeNewMessage = live.size();
        int reconnectBeforeNewMessage = reconnected.size();
        String newKey = UUID.randomUUID().toString();
        var later = send(CUSTOMER_PATH, id, owner, newKey, QUESTION);
        var laterRow = messages.findByConversationIdAndClientMessageId(id, newKey).orElseThrow();
        assertMessage(later, laterRow.getId(), 4, CUSTOMER.name(), MASKED_QUESTION);
        var newMessages = history(id, owner, 3).path("messages");
        assertThat(newMessages.size()).isOne();
        var laterMessage = newMessages.path(0);
        assertMessage(laterMessage, laterRow.getId(), 4, CUSTOMER.name(), MASKED_QUESTION);
        assertThat(live).hasSize(liveBeforeNewMessage + 1);
        assertCreated(live.getLast(), laterMessage);
        assertThat(reconnected).hasSize(reconnectBeforeNewMessage + 1);
        assertCreated(reconnected.getLast(), laterMessage);
        assertThat(messages.findByConversationIdAndSourceCustomerMessageId(id, laterRow.getId())).isEmpty();
        assertThat(messages.findAll()).filteredOn(message -> message.getConversationId() == id)
            .extracting(MessageEntity::getId, MessageEntity::getSeq, MessageEntity::getAuthorType)
            .containsExactlyInAnyOrder(tuple(source.getId(), 1L, CUSTOMER), tuple(shipment.getId(), 2L, AI),
                tuple(reply.path("id").asLong(), 3L, AGENT), tuple(laterRow.getId(), 4L, CUSTOMER));
        assertThat(messages.findById(shipment.getId()).orElseThrow()).usingRecursiveComparison().isEqualTo(shipment);
        var current = conversations.findById(id).orElseThrow();
        assertThat(current.getStatus()).isEqualTo(HUMAN_ACTIVE);
        assertThat(current.getAssigneeMemberId()).isEqualTo(AGENT_MEMBER);
        assertThat(current.getLastSeq()).isEqualTo(4);
        verify(shipments).findOrder(ORDER, OWNER);
        verify(shipments).findShipment(ORDER, OWNER);
        verifyNoMoreInteractions(shipments);
    }

    @Test
    void discardsUncommittedShipmentAfterAgentAcceptanceAndReply() throws Exception {
        long memberId = OWNER + 20;
        var lookupEntered = new CountDownLatch(1);
        var releaseLookup = new CountDownLatch(1);
        when(shipments.findOrder(ORDER, memberId)).thenReturn(Optional.of(OrderStage.SHIPPING));
        when(shipments.findShipment(ORDER, memberId)).thenAnswer(call -> {
            lookupEntered.countDown();
            assertThat(releaseLookup.await(30, SECONDS)).as("완료된 배송 조회 결과를 반환한다").isTrue();
            return Optional.of(ShipmentState.IN_TRANSIT);
        });
        doAnswer(call -> {
            events.publishEvent(call.getArgument(0, ConversationStreamEvent.class));
            return null;
        }).when(publisher).publish(any(ConversationStreamEvent.class));
        useInMemoryTickets();

        String owner = bearer(memberId, MemberRole.CUSTOMER);
        String agent = bearer(AGENT_MEMBER, MemberRole.MANAGER);
        long id = Long.parseLong(body(mvc.perform(post(CUSTOMER_PATH).header("Authorization", owner)
            .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"EN\"}"))).path("id").asString());
        var live = subscribe(id, owner, 0);
        assertSnapshot(live.getFirst(), 0, AI_ACTIVE.name(), 0, List.of());

        var logger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var audit = new ListAppender<ILoggingEvent>();
        audit.start();
        logger.addAppender(audit);
        String sourceKey = UUID.randomUUID().toString();
        try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
            var original = requests.submit(() -> send(CUSTOMER_PATH, id, owner, sourceKey, QUESTION));
            try {
                assertThat(lookupEntered.await(10, SECONDS)).as("배송 조회가 상담원 수락 전에 시작된다").isTrue();
                var source = messages.findByConversationIdAndClientMessageId(id, sourceKey).orElseThrow();
                var reply = requests.submit(() -> acceptAndReply(id, owner, agent)).get(10, SECONDS);
                var accepted = conversations.findById(id).orElseThrow();
                assertThat(accepted.getStatus()).isEqualTo(HUMAN_ACTIVE);
                assertThat(accepted.getAssigneeMemberId()).isEqualTo(AGENT_MEMBER);

                var historyBeforeResult = history(id, owner, 0);
                var customerMessage = historyBeforeResult.path("messages").path(0);
                var agentMessage = historyBeforeResult.path("messages").path(1);
                assertMessage(customerMessage, source.getId(), 1, CUSTOMER.name(), MASKED_QUESTION);
                assertMessage(agentMessage, reply.path("id").asLong(), 2, AGENT.name(), AGENT_REPLY);
                assertThat(historyBeforeResult.path("messages")).containsExactly(customerMessage, agentMessage);
                assertThat(live).hasSize(5);
                assertCreated(live.get(1), customerMessage);
                assertThat(live.get(2).path("status").asString()).isEqualTo(WAITING_AGENT.name());
                assertThat(live.get(3).path("status").asString()).isEqualTo(HUMAN_ACTIVE.name());
                assertCreated(live.getLast(), agentMessage);
                var framesBeforeResult = List.copyOf(live);
                var transitionsBeforeResult = conversationEvents.findByConversationIdOrderByIdAsc(id);
                assertThat(transitionsBeforeResult)
                    .extracting(ConversationEventEntity::getKind, ConversationEventEntity::getFromStatus, ConversationEventEntity::getToStatus)
                    .containsExactly(tuple(HANDOFF_REQUESTED, AI_ACTIVE, WAITING_AGENT), tuple(ASSIGNED, WAITING_AGENT, HUMAN_ACTIVE));

                assertThat(original.isDone()).as("상담원 답변이 커밋될 때까지 배송 조회가 대기한다").isFalse();
                releaseLookup.countDown();
                assertMessage(original.get(10, SECONDS), source.getId(), 1, CUSTOMER.name(), MASKED_QUESTION);

                assertThat(messages.findByConversationIdAndSourceCustomerMessageId(id, source.getId())).isEmpty();
                assertThat(conversations.findById(id).orElseThrow().getLastSeq()).isEqualTo(2);
                verify(publisher, never()).publish(argThat(event -> event.authorType() == AI));
                assertThat(history(id, owner, 0)).isEqualTo(historyBeforeResult);
                assertThat(live).containsExactlyElementsOf(framesBeforeResult);
                var reconnected = subscribe(id, owner, 1);
                assertThat(reconnected).hasSize(1);
                assertSnapshot(reconnected.getFirst(), 1, HUMAN_ACTIVE.name(), 2, List.of(agentMessage));
                assertThat(conversationEvents.findByConversationIdOrderByIdAsc(id))
                    .usingRecursiveComparison().isEqualTo(transitionsBeforeResult);
                String auditSuffix = " actorMemberId=" + AGENT_MEMBER + " target=conversation:" + id + " result=SUCCESS";
                assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("action=CONVERSATION_ASSIGN" + auditSuffix, "action=CONVERSATION_MESSAGE_SEND" + auditSuffix);
            } finally {
                releaseLookup.countDown();
            }
        } finally {
            logger.detachAppender(audit);
            audit.stop();
        }
        verify(shipments).findShipment(ORDER, memberId);
    }

    @Test
    void systemHandoffReasonAndActorRemainVisibleAfterTheOperatorsFirstAcceptance() throws Exception {
        long memberId = OWNER + 10;
        long operatorId = AGENT_MEMBER + 10;
        String owner = bearer(memberId, MemberRole.CUSTOMER);
        String operator = bearer(operatorId, MemberRole.MANAGER);
        String reader = bearer(AGENT_MEMBER + 11, MemberRole.STAFF);
        long id = Long.parseLong(body(mvc.perform(post(CUSTOMER_PATH).header("Authorization", owner)
            .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"EN\"}"))).path("id").asString());
        when(shipments.findOrder(ORDER, memberId)).thenThrow(new IllegalStateException("Synthetic shipment lookup failure"));

        var logger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var audit = new ListAppender<ILoggingEvent>();
        audit.start();
        logger.addAppender(audit);
        try {
            mvc.perform(post(ADMIN_PATH + "/{id}/assign", id).header("Authorization", operator))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_021"));
            var active = conversations.findById(id).orElseThrow();
            assertThat(active.getStatus()).isEqualTo(AI_ACTIVE);
            assertThat(active.getHandoffReason()).isNull();
            assertThat(conversationEvents.findByConversationIdOrderByIdAsc(id)).isEmpty();

            send(CUSTOMER_PATH, id, owner, UUID.randomUUID().toString(), QUESTION);
            var waiting = conversations.findById(id).orElseThrow();
            assertThat(waiting.getStatus()).isEqualTo(WAITING_AGENT);
            assertThat(waiting.getHandoffReason()).isEqualTo(AI_FAILURE);
            var storedEvents = conversationEvents.findByConversationIdOrderByIdAsc(id);
            assertThat(storedEvents).hasSize(1);
            var handoff = storedEvents.getFirst();
            assertThat(handoff.getKind()).isEqualTo(HANDOFF_REQUESTED);
            assertThat(handoff.getFromStatus()).isEqualTo(AI_ACTIVE);
            assertThat(handoff.getToStatus()).isEqualTo(WAITING_AGENT);
            assertThat(handoff.getActorType()).isEqualTo(SYSTEM);
            assertThat(handoff.getActorMemberId()).isNull();
            assertThat(handoff.getReason()).isEqualTo(AI_FAILURE);
            assertThat(handoff.getOccurredAt()).isEqualTo(waiting.getHandoffRequestedAt());

            var before = body(mvc.perform(get(ADMIN_PATH + "/{id}", id).header("Authorization", reader)));
            var beforeSummary = before.path("conversation");
            var beforeEvents = before.path("events");
            assertThat(beforeSummary.path("status").path("code").asString()).isEqualTo(WAITING_AGENT.name());
            assertThat(beforeSummary.path("handoffReason").path("code").asString()).isEqualTo(AI_FAILURE.name());
            assertThat(Instant.parse(beforeSummary.path("handoffRequestedAt").asString())).isEqualTo(handoff.getOccurredAt());
            assertThat(beforeEvents.size()).isEqualTo(1);
            var observedHandoff = beforeEvents.get(0);
            assertThat(observedHandoff.path("kind").path("code").asString()).isEqualTo(HANDOFF_REQUESTED.name());
            assertThat(observedHandoff.path("actorType").path("code").asString()).isEqualTo(SYSTEM.name());
            assertThat(observedHandoff.path("actorMemberId").isNull()).isTrue();
            assertThat(observedHandoff.path("reason")).isEqualTo(beforeSummary.path("handoffReason"));
            assertThat(Instant.parse(observedHandoff.path("occurredAt").asString())).isEqualTo(handoff.getOccurredAt());

            mvc.perform(post(ADMIN_PATH + "/{id}/assign", id).header("Authorization", operator)).andExpect(status().isOk());
            var accepted = conversations.findById(id).orElseThrow();
            assertThat(accepted.getStatus()).isEqualTo(HUMAN_ACTIVE);
            assertThat(accepted.getHandoffReason()).isEqualTo(AI_FAILURE);
            assertThat(accepted.getAssigneeMemberId()).isEqualTo(operatorId);
            var refreshedEvents = conversationEvents.findByConversationIdOrderByIdAsc(id);
            assertThat(refreshedEvents)
                .extracting(ConversationEventEntity::getKind, ConversationEventEntity::getActorType, ConversationEventEntity::getActorMemberId,
                    ConversationEventEntity::getReason)
                .containsExactly(tuple(HANDOFF_REQUESTED, SYSTEM, null, AI_FAILURE), tuple(ASSIGNED, ADMIN, operatorId, null));
            assertThat(refreshedEvents.getFirst().getId()).isEqualTo(handoff.getId());

            var after = body(mvc.perform(get(ADMIN_PATH + "/{id}", id).header("Authorization", reader)));
            assertThat(after.path("conversation").path("status").path("code").asString()).isEqualTo(HUMAN_ACTIVE.name());
            assertThat(after.path("conversation").path("handoffReason")).isEqualTo(beforeSummary.path("handoffReason"));
            assertThat(after.path("conversation").path("handoffRequestedAt")).isEqualTo(beforeSummary.path("handoffRequestedAt"));
            var afterEvents = after.path("events");
            assertThat(afterEvents.size()).isEqualTo(2);
            assertThat(afterEvents.get(0)).isEqualTo(observedHandoff);
            var assignment = afterEvents.get(1);
            assertThat(assignment.path("kind").path("code").asString()).isEqualTo(ASSIGNED.name());
            assertThat(assignment.path("actorType").path("code").asString()).isEqualTo(ADMIN.name());
            assertThat(assignment.path("actorMemberId").asString()).isEqualTo(Long.toString(operatorId));
            assertThat(assignment.path("reason").isNull()).isTrue();
            String assignmentAudit = "action=CONVERSATION_ASSIGN actorMemberId=" + operatorId + " target=conversation:" + id + " result=";
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly(assignmentAudit + "FAILURE", assignmentAudit + "SUCCESS");
        } finally {
            logger.detachAppender(audit);
            audit.stop();
        }
        verify(shipments).findOrder(ORDER, memberId);
        verifyNoMoreInteractions(shipments);
    }

    private void forwardStreamEvents(CountDownLatch publicationEntered, CountDownLatch releasePublication) {
        doAnswer(call -> {
            ConversationStreamEvent event = call.getArgument(0);
            if (event.type() == ConversationStreamEvent.Type.SHIPMENT_ANSWER_CREATED) {
                publicationEntered.countDown();
                assertThat(releasePublication.await(30, SECONDS)).as("지연한 배송 이벤트의 발행을 해제한다").isTrue();
            }
            // 최선 노력 전달에서 대기 이벤트 하나를 누락해 수락 이벤트가 기존 연결의 순번 빈틈을 메운다.
            if (event.conversationStatus() != WAITING_AGENT) {
                events.publishEvent(event);
            }
            return null;
        }).when(publisher).publish(any(ConversationStreamEvent.class));
    }

    private void useInMemoryTickets() {
        Map<String, ConversationStreamGrant> grants = new ConcurrentHashMap<>();
        doAnswer(call -> {
            grants.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(tickets).save(anyString(), any(), any());
        when(tickets.consume(anyString())).thenAnswer(call -> Optional.ofNullable(grants.remove(call.getArgument(0))));
    }

    private List<JsonNode> subscribe(long id, String owner, long afterSeq) throws Exception {
        var ticket = body(mvc.perform(post(CUSTOMER_PATH + "/{id}/stream-tickets", id).header("Authorization", owner)));
        assertThat(ticket.path("path").asString()).isEqualTo("/ws/v1/support");
        var session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(UUID.randomUUID().toString());
        when(session.getUri()).thenReturn(URI.create(ticket.path("path").asString() + "?ticket=" + ticket.path("ticket").asString()));
        var frames = new CopyOnWriteArrayList<JsonNode>();
        doAnswer(call -> {
            TextMessage message = call.getArgument(0);
            frames.add(json.readTree(message.getPayload()));
            return null;
        }).when(session).sendMessage(any(TextMessage.class));
        sessions.add(session);
        stream.afterConnectionEstablished(session);
        stream.handleMessage(session, new TextMessage("{\"type\":\"subscribe\",\"afterSeq\":" + afterSeq + "}"));
        return frames;
    }

    private JsonNode acceptAndReply(long id, String owner, String agent) throws Exception {
        mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header("Authorization", owner))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value(WAITING_AGENT.name()));
        mvc.perform(post(ADMIN_PATH + "/{id}/assign", id).header("Authorization", agent))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.conversation.status.code").value(HUMAN_ACTIVE.name()))
            .andExpect(jsonPath("$.dataBody.conversation.assigneeMemberId").value(Long.toString(AGENT_MEMBER)));
        return send(ADMIN_PATH, id, agent, UUID.randomUUID().toString(), AGENT_REPLY);
    }

    private void assertOtherMemberCannotReadOrSubscribe(long id) throws Exception {
        String other = bearer(OTHER_MEMBER, MemberRole.CUSTOMER);
        mvc.perform(get(CUSTOMER_PATH + "/{id}/messages", id).param("cursor", "1").header("Authorization", other))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"));
        mvc.perform(post(CUSTOMER_PATH + "/{id}/stream-tickets", id).header("Authorization", other))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"));
    }

    private JsonNode send(String path, long id, String authorization, String key, String content) throws Exception {
        return body(mvc.perform(post(path + "/{id}/messages", id).header("Authorization", authorization).header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("content", content)))));
    }

    private JsonNode history(long id, String owner, long cursor) throws Exception {
        return body(mvc.perform(get(CUSTOMER_PATH + "/{id}/messages", id).param("cursor", Long.toString(cursor)).header("Authorization", owner)));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("dataBody");
    }

    private static void assertSnapshot(JsonNode frame, long afterSeq, String status, long lastSeq, List<JsonNode> expectedMessages) {
        assertThat(frame.path("type").asString()).isEqualTo("snapshot");
        assertThat(frame.path("afterSeq").asLong()).isEqualTo(afterSeq);
        assertThat(frame.path("conversation").path("status").asString()).isEqualTo(status);
        assertThat(frame.path("conversation").path("lastSeq").asLong()).isEqualTo(lastSeq);
        assertThat(frame.path("messages")).containsExactlyElementsOf(expectedMessages);
        assertThat(frame.path("truncated").asBoolean()).isFalse();
    }

    private static void assertCreated(JsonNode frame, JsonNode expectedMessage) {
        assertThat(frame.path("type").asString()).isEqualTo("message.created");
        assertThat(frame.path("message")).isEqualTo(expectedMessage);
    }

    private static void assertMessage(JsonNode message, long id, long seq, String author, String content) {
        assertThat(message.path("id").asString()).isEqualTo(Long.toString(id));
        assertThat(message.path("seq").asLong()).isEqualTo(seq);
        assertThat(message.path("authorType").asString()).isEqualTo(author);
        assertThat(message.path("content").asString()).isEqualTo(content);
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }
}
