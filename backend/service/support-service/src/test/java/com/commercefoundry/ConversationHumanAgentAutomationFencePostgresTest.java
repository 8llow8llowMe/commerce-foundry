package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.CUSTOMER;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses.AppendedMessage;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.OrderStage;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.ShipmentState;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(classes = ConversationFaqFailureWebTest.FixtureApplication.class, properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=true", "ai.enabled=false",
    "support.shipment-answer.enabled=true", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
// The shared fixture excludes Feign registration for these unused clients.
@MockitoBean(types = {SupportAssignmentEligibilityClient.class, SupportAiUsageMetricsClient.class, SupportAiFailureMetricsClient.class, SupportAiUsageClient.class})
class ConversationHumanAgentAutomationFencePostgresTest {
    private static final long ADMIN = 99L;
    private static final long ORDER = 4_611_686_018_427_387_904L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private ConversationWebUseCase web;
    @Autowired private ConversationAdminUseCase admin;
    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationEventRepository conversationEvents;
    @Autowired private MessageRepository messages;
    @Autowired private KnowledgeProcessor knowledge;
    @Autowired private Clock clock;
    @MockitoBean private FaqDecisionPort faqDecision;
    @MockitoBean private OwnedShipmentQueryPort shipments;
    @MockitoBean private ConversationEventPublishPort publisher;

    @Test
    void suppressesPermittedFaqWhenAgentAcceptsDuringModelDecision() throws Exception {
        long memberId = 11L;
        long conversationId = openConversation(memberId);
        String question = "Is this fabric cotton?";
        var now = clock.instant();
        var draft = knowledge.create(KnowledgeType.FAQ, KnowledgeLocale.EN,
            new KnowledgeRevision.Content(question, "Synthetic materials FAQ.", KnowledgeCategory.MATERIAL, now.minusSeconds(5), null));
        knowledge.approve(draft.documentId(), 1, draft.version(), ADMIN, now);
        knowledge.publish(draft.documentId(), 1, now);
        var decision = new PausedResponse();
        when(faqDecision.permitsAnswer(eq(conversationId), anyLong(), eq(question))).thenAnswer(call -> decision.respondWith(true));

        long messageId = acceptAndReplayWhileAutomationRuns(conversationId, memberId, question, decision);

        verify(faqDecision).permitsAnswer(conversationId, messageId, question);
        verifyNoMoreInteractions(faqDecision);
        verifyNoInteractions(shipments);
    }

    @Test
    void suppressesConfirmedShipmentWhenAgentAcceptsDuringShipmentLookup() throws Exception {
        long memberId = 12L;
        long conversationId = openConversation(memberId);
        var lookup = new PausedResponse();
        when(shipments.findOrder(ORDER, memberId)).thenReturn(Optional.of(OrderStage.SHIPPING));
        when(shipments.findShipment(ORDER, memberId)).thenAnswer(call -> lookup.respondWith(Optional.of(ShipmentState.IN_TRANSIT)));

        acceptAndReplayWhileAutomationRuns(conversationId, memberId, "Track order " + ORDER, lookup);

        verify(shipments).findOrder(ORDER, memberId);
        verify(shipments).findShipment(ORDER, memberId);
        verifyNoMoreInteractions(shipments);
        verifyNoInteractions(faqDecision);
    }

    private long acceptAndReplayWhileAutomationRuns(long conversationId, long memberId, String content, PausedResponse automation) throws Exception {
        String key = UUID.randomUUID().toString();
        MessageEntity source;
        AppendedMessage original;
        AppendedMessage pendingReplay;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var append = executor.submit(() -> web.appendWithFaq(conversationId, memberId, null, key, content, true));
            try {
                automation.awaitEntered(append);
                // The test thread can read the source while the external response is still paused.
                source = messages.findByConversationIdAndClientMessageId(conversationId, key).orElseThrow();
                assertThat(source.getAuthorType()).isEqualTo(CUSTOMER);
                assertThat(source.getSeq()).isOne();
                assertThat(conversations.findById(conversationId).orElseThrow().getStatus()).isEqualTo(AI_ACTIVE);
                verify(publisher).publish(customerEvent(source));

                var accepted = executor.submit(() -> {
                    assertThat(web.requestHandoff(conversationId, memberId, null).status()).isEqualTo(WAITING_AGENT.name());
                    return admin.assign(conversationId, ADMIN);
                }).get(10, SECONDS);
                assertThat(accepted.conversation().status().code()).isEqualTo(HUMAN_ACTIVE.name());
                assertThat(accepted.conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
                assertCommittedAcceptance(conversationId, source.getSeq());

                pendingReplay = executor.submit(() -> web.appendWithFaq(conversationId, memberId, null, key, content, true)).get(10, SECONDS);
                assertThat(append.isDone()).as("original append is still waiting for automation").isFalse();
            } finally {
                automation.release.countDown();
            }
            original = append.get(10, SECONDS);
        }

        assertThat(original.id()).isEqualTo(Long.toString(source.getId()));
        assertThat(original.seq()).isEqualTo(source.getSeq());
        assertThat(original.authorType()).isEqualTo(CUSTOMER.name());
        assertThat(original.faqAnswer()).isNull();
        assertThat(original.faqNotice()).isNull();
        assertThat(pendingReplay).isEqualTo(original);
        assertThat(web.appendWithFaq(conversationId, memberId, null, key, content, true)).isEqualTo(original);

        var history = web.messages(conversationId, memberId, null, 0, 10);
        assertThat(history.messages()).singleElement().satisfies(message -> {
            assertThat(message.id()).isEqualTo(original.id());
            assertThat(message.seq()).isEqualTo(original.seq());
            assertThat(message.authorType()).isEqualTo(CUSTOMER.name());
        });
        assertThat(messages.findAll()).filteredOn(message -> message.getConversationId() == conversationId)
            .extracting(MessageEntity::getId).containsExactly(source.getId());
        assertCommittedAcceptance(conversationId, source.getSeq());
        assertPublishedEvents(source);
        return source.getId();
    }

    private long openConversation(long memberId) {
        return Long.parseLong(web.open(memberId, null, new ConversationOpenCommand(ConversationLocale.EN)).id());
    }

    private void assertCommittedAcceptance(long conversationId, long sourceSeq) {
        var conversation = conversations.findById(conversationId).orElseThrow();
        assertThat(conversation.getStatus()).isEqualTo(HUMAN_ACTIVE);
        assertThat(conversation.getAssigneeMemberId()).isEqualTo(ADMIN);
        assertThat(conversation.getLastSeq()).isEqualTo(sourceSeq);
        assertThat(conversationEvents.findByConversationIdOrderByIdAsc(conversationId)).satisfiesExactly(
            handoff -> {
                assertThat(handoff.getKind()).isEqualTo(ConversationEventKind.HANDOFF_REQUESTED);
                assertThat(handoff.getReason()).isEqualTo(HandoffReason.CUSTOMER_REQUEST);
            },
            assignment -> {
                assertThat(assignment.getKind()).isEqualTo(ConversationEventKind.ASSIGNED);
                assertThat(assignment.getFromStatus()).isEqualTo(WAITING_AGENT);
                assertThat(assignment.getToStatus()).isEqualTo(HUMAN_ACTIVE);
                assertThat(assignment.getActorMemberId()).isEqualTo(ADMIN);
                assertThat(assignment.getAssigneeMemberId()).isEqualTo(ADMIN);
            });
    }

    private void assertPublishedEvents(MessageEntity source) {
        var capture = ArgumentCaptor.forClass(ConversationStreamEvent.class);
        verify(publisher, atLeastOnce()).publish(capture.capture());
        var events = capture.getAllValues();
        assertThat(events).filteredOn(event -> event.type() == ConversationStreamEvent.Type.CONVERSATION_STATUS_CHANGED).containsExactly(
            ConversationStreamEvent.statusChanged(source.getConversationId(), WAITING_AGENT, source.getSeq()),
            ConversationStreamEvent.statusChanged(source.getConversationId(), HUMAN_ACTIVE, source.getSeq()));
        // Replays may republish the same customer message and cursor.
        assertThat(events).filteredOn(event -> event.type() != ConversationStreamEvent.Type.CONVERSATION_STATUS_CHANGED).containsOnly(customerEvent(source));
    }

    private static ConversationStreamEvent customerEvent(MessageEntity source) {
        return ConversationStreamEvent.messageCreated(source.getConversationId(), source.getId(), source.getSeq(), CUSTOMER, source.getStatus(), source.getContent());
    }

    private static final class PausedResponse {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        private <T> T respondWith(T response) throws InterruptedException {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).as("automation is outside the DB transaction").isFalse();
            entered.countDown();
            assertThat(release.await(30, SECONDS)).as("release the successful automation response").isTrue();
            return response;
        }

        private void awaitEntered(Future<?> append) throws Exception {
            if (!entered.await(10, SECONDS)) {
                append.get(1, SECONDS);
                throw new AssertionError("Customer append completed without reaching the automation seam");
            }
        }
    }
}
