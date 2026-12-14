package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType.ADMIN;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.ASSIGNED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.HANDOFF_CANCELLED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.HANDOFF_REQUESTED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.STATUS_CHANGED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale.EN;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.CLOSED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason.CUSTOMER_REQUEST;
import static com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.AGENT;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.global.messaging.OutboxEntity;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import org.assertj.core.groups.Tuple;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.ConversationReopenTransitionPostgresTest$FollowUpInsertProbe",
    "support.ai.enabled=false", "ai.enabled=false", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationReopenTransitionPostgresTest {

    private static final long OPERATOR_ID = 471_540_001L;
    private static final long STAFF_ID = 471_540_002L;
    private static final String CUSTOMER_PATH = "/api/v1/support/conversations";
    private static final String ADMIN_PATH = "/api/v1/admin/support/conversations/{id}";
    private static final String MESSAGE_KEY = "00000000-0000-4000-8000-000000047154";
    private static final String LATE_KEY = "00000000-0000-4000-8000-000000047155";
    private static final String ORIGINAL_QUESTION = "Synthetic original question.";
    private static final String FOLLOW_UP_QUESTION = "Synthetic follow-up question.";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationEventRepository events;
    @Autowired private MessageRepository messages;
    @Autowired private OutboxRepository outbox;

    @ParameterizedTest
    @EnumSource(value = ConversationStatus.class, names = {"RESOLVED", "CLOSED"})
    void terminalConversationStaysReadableAndTheCustomerOpensASeparateFollowUp(ConversationStatus terminal) throws Exception {
        long ownerId = 471_540_010L + terminal.ordinal();
        String owner = bearer(ownerId, MemberRole.CUSTOMER);
        String operator = bearer(OPERATOR_ID, MemberRole.MANAGER);
        long originalId = id(open(owner, "KO"));
        var originalMessage = body(append(originalId, owner, MESSAGE_KEY, ORIGINAL_QUESTION).andExpect(status().isOk()));
        requestHandoff(originalId, owner).andExpect(status().isOk());
        assign(originalId, operator).andExpect(status().isOk());
        var active = conversations.findById(originalId).orElseThrow();
        var originalNotice = outboxSnapshot(originalId);
        assertThat(originalNotice).hasSize(1);
        long noticesBeforeFollowUp = outbox.count();

        changeStatus(originalId, bearer(STAFF_ID, MemberRole.STAFF), terminal).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.dataHeader.resultCode").value("SECURITY_005"));
        assertThat(conversations.findById(originalId).orElseThrow().getVersion()).isEqualTo(active.getVersion());
        finishWithRetries(originalId, operator, terminal);

        var ended = conversations.findById(originalId).orElseThrow();
        assertThat(ended.getStatus()).isEqualTo(terminal);
        assertThat(ended.getAssigneeMemberId()).isEqualTo(OPERATOR_ID);
        assertThat(ended.getOpenMemberId()).isNull();
        assertThat(ended.getVersion()).isEqualTo(active.getVersion() + 1);
        var originalEvents = events.findByConversationIdOrderByIdAsc(originalId);
        assertThat(originalEvents).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED, ASSIGNED, STATUS_CHANGED);
        var endEvent = originalEvents.getLast();
        assertThat(endEvent.getFromStatus()).isEqualTo(HUMAN_ACTIVE);
        assertThat(endEvent.getToStatus()).isEqualTo(terminal);
        assertThat(endEvent.getActorType()).isEqualTo(ADMIN);
        assertThat(endEvent.getActorMemberId()).isEqualTo(OPERATOR_ID);

        requestHandoff(originalId, owner).andExpect(status().isConflict())
            .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_020"));
        append(originalId, owner, LATE_KEY, FOLLOW_UP_QUESTION).andExpect(status().isConflict())
            .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_011"));
        assertThat(body(append(originalId, owner, MESSAGE_KEY, ORIGINAL_QUESTION).andExpect(status().isOk()))).isEqualTo(originalMessage);

        var next = open(owner, "EN");
        long nextId = id(next);
        assertThat(nextId).isNotEqualTo(originalId);
        assertThat(next.path("status").asString()).isEqualTo("AI_ACTIVE");
        assertThat(next.path("lastSeq").asLong()).isZero();
        assertThat(open(owner, "KO")).isEqualTo(next);
        assertThat(conversations.findAll()).filteredOn(row -> Long.valueOf(ownerId).equals(row.getMemberId()))
            .extracting(ConversationEntity::getId).containsExactlyInAnyOrder(originalId, nextId);
        var nextMessage = body(append(nextId, owner, MESSAGE_KEY, FOLLOW_UP_QUESTION).andExpect(status().isOk()));
        assertThat(id(nextMessage)).isNotEqualTo(id(originalMessage));
        assertThat(nextMessage.path("seq").asLong()).isEqualTo(1);
        var firstHandoff = body(requestHandoff(nextId, owner).andExpect(status().isOk()));
        assertThat(firstHandoff.path("status").asString()).isEqualTo("WAITING_AGENT");
        var firstNotice = outboxSnapshot(nextId);
        assertThat(firstNotice).hasSize(1);
        var waitingVersion = conversations.findById(nextId).orElseThrow().getVersion();
        assertThat(body(requestHandoff(nextId, owner).andExpect(status().isOk()))).isEqualTo(firstHandoff);
        assertThat(conversations.findById(nextId).orElseThrow().getVersion()).isEqualTo(waitingVersion);
        assertThat(events.findByConversationIdOrderByIdAsc(nextId)).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED);
        assertThat(outboxSnapshot(nextId)).isEqualTo(firstNotice);

        mvc.perform(get(CUSTOMER_PATH + "/{id}", originalId).header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.status").value(terminal.name()));
        mvc.perform(get(CUSTOMER_PATH + "/{id}/messages", originalId).header("Authorization", owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.messages.length()").value(1))
            .andExpect(jsonPath("$.dataBody.messages[0].content").value(ORIGINAL_QUESTION));
        assertThat(conversations.findById(originalId).orElseThrow().getVersion()).isEqualTo(ended.getVersion());
        assertThat(events.findByConversationIdOrderByIdAsc(originalId)).extracting(ConversationEventEntity::getId)
            .containsExactlyElementsOf(originalEvents.stream().map(ConversationEventEntity::getId).toList());
        assertThat(outboxSnapshot(originalId)).isEqualTo(originalNotice);
        assertThat(outbox.count()).isEqualTo(noticesBeforeFollowUp + 1);
    }

    @Test
    void cancelledFollowUpHandoffRejectsOperatorReplyUntilAccepted() throws Exception {
        long ownerId = 471_540_020L;
        String owner = bearer(ownerId, MemberRole.CUSTOMER);
        String operator = bearer(OPERATOR_ID, MemberRole.MANAGER);
        String replyKey = "00000000-0000-4000-8000-000000047156";
        String replyContent = "Synthetic operator reply.";

        long originalId = id(open(owner, "KO"));
        append(originalId, owner, MESSAGE_KEY, ORIGINAL_QUESTION).andExpect(status().isOk());
        requestHandoff(originalId, owner).andExpect(status().isOk());
        assign(originalId, operator).andExpect(status().isOk());
        changeStatus(originalId, operator, RESOLVED).andExpect(status().isOk());
        var original = storedConversation(originalId);
        assertThat(original.conversation().getStatus()).isEqualTo(RESOLVED);
        assertThat(original.messages()).extracting(MessageEntity::getContent).containsExactly(ORIGINAL_QUESTION);
        assertThat(original.history()).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED, ASSIGNED, STATUS_CHANGED);
        assertThat(original.notices()).hasSize(1);
        long noticeCount = outbox.count();

        long nextId = id(open(owner, "EN"));
        assertThat(nextId).isNotEqualTo(originalId);
        append(nextId, owner, MESSAGE_KEY, FOLLOW_UP_QUESTION).andExpect(status().isOk());
        requestHandoff(nextId, owner).andExpect(status().isOk());
        var waiting = storedConversation(nextId);
        assertThat(waiting.conversation().getMemberId()).isEqualTo(ownerId);
        assertThat(waiting.conversation().getStatus()).isEqualTo(WAITING_AGENT);
        assertThat(waiting.conversation().getLastSeq()).isEqualTo(1);
        assertThat(waiting.conversation().getHandoffReason()).isEqualTo(CUSTOMER_REQUEST);
        assertThat(waiting.conversation().getHandoffRequestedAt()).isNotNull();
        assertThat(waiting.messages()).extracting(MessageEntity::getContent).containsExactly(FOLLOW_UP_QUESTION);
        assertThat(waiting.history()).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED);
        assertThat(waiting.notices()).singleElement().satisfies(row -> assertHandoffNotice(row, waiting.history().getFirst()));

        cancelHandoff(originalId, owner).andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_020"));
        assertThat(storedConversation(originalId)).usingRecursiveComparison().isEqualTo(original);
        assertThat(storedConversation(nextId)).usingRecursiveComparison().isEqualTo(waiting);

        var cancelledResponse = body(cancelHandoff(nextId, owner).andExpect(status().isOk()));
        var cancelled = storedConversation(nextId);
        assertThat(cancelled.conversation().getStatus()).isEqualTo(AI_ACTIVE);
        assertThat(cancelled.conversation().getOpenMemberId()).isEqualTo(ownerId);
        assertThat(cancelled.conversation().getHandoffReason()).isNull();
        assertThat(cancelled.conversation().getHandoffRequestedAt()).isNull();
        assertThat(cancelled.conversation().getAssigneeMemberId()).isNull();
        assertThat(cancelled.conversation().getLastSeq()).isEqualTo(1);
        assertThat(cancelled.history()).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED, HANDOFF_CANCELLED);
        assertThat(cancelled.notices()).usingRecursiveComparison().isEqualTo(waiting.notices());
        assertThat(cancelled.messages()).usingRecursiveComparison().isEqualTo(waiting.messages());
        assertThat(body(cancelHandoff(nextId, owner).andExpect(status().isOk()))).isEqualTo(cancelledResponse);
        assertThat(storedConversation(nextId)).usingRecursiveComparison().isEqualTo(cancelled);

        var auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var audit = new ListAppender<ILoggingEvent>();
        audit.start();
        auditLogger.addAppender(audit);
        JsonNode reply;
        try {
            sendReply(nextId, operator, replyKey, replyContent).andExpect(status().isConflict())
                .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_023"));
            assertThat(storedConversation(nextId)).usingRecursiveComparison().isEqualTo(cancelled);
            assertThat(messages.findByConversationIdAndClientMessageId(nextId, replyKey)).isEmpty();

            requestHandoff(nextId, owner).andExpect(status().isOk());
            var requeuedNotices = outboxRows(nextId);
            assertThat(requeuedNotices).hasSize(2);
            assertThat(requeuedNotices.getFirst()).usingRecursiveComparison().isEqualTo(waiting.notices().getFirst());
            assign(nextId, operator).andExpect(status().isOk())
                .andExpect(jsonPath("$.dataBody.conversation.status.code").value(HUMAN_ACTIVE.name()))
                .andExpect(jsonPath("$.dataBody.conversation.assigneeMemberId").value(Long.toString(OPERATOR_ID)));
            assertThat(outboxRows(nextId)).usingRecursiveComparison().isEqualTo(requeuedNotices);
            reply = body(sendReply(nextId, operator, replyKey, replyContent).andExpect(status().isOk())
                .andExpect(jsonPath("$.dataBody.seq").value(2)).andExpect(jsonPath("$.dataBody.authorType.code").value(AGENT.name())));
            assertThat(outboxRows(nextId)).usingRecursiveComparison().isEqualTo(requeuedNotices);
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
        assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
            auditLine("CONVERSATION_MESSAGE_SEND", nextId, "FAILURE"), auditLine("CONVERSATION_ASSIGN", nextId, "SUCCESS"),
            auditLine("CONVERSATION_MESSAGE_SEND", nextId, "SUCCESS"));

        var accepted = storedConversation(nextId);
        assertThat(accepted.conversation().getLastSeq()).isEqualTo(2);
        assertThat(accepted.messages()).satisfiesExactly(
            row -> assertThat(row).usingRecursiveComparison().isEqualTo(waiting.messages().getFirst()),
            row -> assertThat(tuple(row.getId(), row.getSeq(), row.getAuthorType(), row.getAuthorMemberId(), row.getClientMessageId(), row.getContent()))
                .isEqualTo(tuple(id(reply), 2L, AGENT, OPERATOR_ID, replyKey, replyContent)));
        assertThat(accepted.history()).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED, HANDOFF_CANCELLED, HANDOFF_REQUESTED, ASSIGNED);
        assertThat(accepted.notices()).satisfiesExactly(
            row -> assertHandoffNotice(row, accepted.history().getFirst()), row -> assertHandoffNotice(row, accepted.history().get(2)));
        assertThat(storedConversation(originalId)).usingRecursiveComparison().isEqualTo(original);
        assertThat(outbox.count()).isEqualTo(noticeCount + 2);
    }

    @ParameterizedTest(name = "{1} / {2}")
    @CsvSource({"471540030, EN, EN", "471540031, KO, EN", "471540032, EN, KO"})
    void concurrentFollowUpOpensAfterResolutionConvergeOnOneNewConversation(long ownerId, ConversationLocale firstLocale, ConversationLocale secondLocale) throws Exception {
        String owner = bearer(ownerId, MemberRole.CUSTOMER);
        String operator = bearer(OPERATOR_ID, MemberRole.MANAGER);
        long originalId = id(open(owner, "KO"));
        append(originalId, owner, MESSAGE_KEY, ORIGINAL_QUESTION).andExpect(status().isOk());
        requestHandoff(originalId, owner).andExpect(status().isOk());
        assign(originalId, operator).andExpect(status().isOk());
        changeStatus(originalId, operator, RESOLVED).andExpect(status().isOk());

        var original = storedConversation(originalId);
        assertThat(original.conversation().getStatus()).isEqualTo(RESOLVED);
        assertThat(original.history()).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED, ASSIGNED, STATUS_CHANGED);
        assertThat(original.messages()).extracting(MessageEntity::getContent).containsExactly(ORIGINAL_QUESTION);
        assertThat(original.notices()).hasSize(1);
        assertThat(conversations.findByOpenMemberId(ownerId)).isEmpty();
        long noticeCount = outbox.count();

        var winner = raceFollowUpOpens(owner, firstLocale, secondLocale);
        long followUpId = id(winner);
        var winnerLocale = ConversationLocale.valueOf(winner.path("locale").asString());
        var loserLocale = winnerLocale == firstLocale ? secondLocale : firstLocale;
        assertThat(followUpId).isNotEqualTo(originalId);
        assertThat(winner.path("status").asString()).isEqualTo(AI_ACTIVE.name());
        assertThat(open(owner, loserLocale.name())).isEqualTo(winner);

        assertThat(conversations.findAll()).filteredOn(row -> Long.valueOf(ownerId).equals(row.getMemberId()))
            .extracting(ConversationEntity::getId).containsExactlyInAnyOrder(originalId, followUpId);
        assertThat(conversations.findByOpenMemberId(ownerId)).hasValueSatisfying(row -> {
            assertThat(row.getId()).isEqualTo(followUpId);
            assertThat(row.getStatus()).isEqualTo(AI_ACTIVE);
            assertThat(row.getLocale()).isEqualTo(winnerLocale);
        });
        assertThat(storedConversation(originalId)).usingRecursiveComparison().isEqualTo(original);
        assertThat(outboxRows(followUpId)).isEmpty();
        assertThat(outbox.count()).isEqualTo(noticeCount);
    }

    private JsonNode raceFollowUpOpens(String owner, ConversationLocale firstLocale, ConversationLocale secondLocale) throws Exception {
        var inserts = new CyclicBarrier(2);
        var requests = Executors.newFixedThreadPool(2);
        try {
            var firstRequest = requests.submit(() -> openAtInsert(owner, firstLocale.name(), inserts));
            var secondRequest = requests.submit(() -> openAtInsert(owner, secondLocale.name(), inserts));
            var first = firstRequest.get(20, SECONDS);
            var second = secondRequest.get(20, SECONDS);
            boolean firstWon = first.andReturn().getResponse().getStatus() == HttpStatus.OK.value();
            var winner = firstWon ? first : second;
            var loser = firstWon ? second : first;
            var winnerLocale = firstWon ? firstLocale : secondLocale;
            loser.andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_016"));
            return body(winner.andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.locale").value(winnerLocale.name())));
        } finally {
            requests.shutdownNow();
            assertThat(requests.awaitTermination(10, SECONDS)).as("follow-up HTTP requests finished").isTrue();
        }
    }

    private ResultActions openAtInsert(String owner, String locale, CyclicBarrier inserts) throws Exception {
        FollowUpInsertProbe.BEFORE_INSERT.set(inserts);
        try {
            var result = postOpen(owner, locale);
            assertThat(FollowUpInsertProbe.BEFORE_INSERT.get()).as("HTTP request reached the conversation INSERT").isNull();
            return result;
        } finally {
            FollowUpInsertProbe.BEFORE_INSERT.remove();
        }
    }

    private StoredConversation storedConversation(long id) {
        return new StoredConversation(conversations.findById(id).orElseThrow(), events.findByConversationIdOrderByIdAsc(id),
            messages.findAll(Sort.by("seq")).stream().filter(row -> row.getConversationId() == id).toList(), outboxRows(id));
    }

    private record StoredConversation(ConversationEntity conversation, List<ConversationEventEntity> history, List<MessageEntity> messages, List<OutboxEntity> notices) {}

    private void assertHandoffNotice(OutboxEntity row, ConversationEventEntity handoff) {
        assertThat(row.getEventType()).isEqualTo("conversation-handoff-requested");
        var payload = json.readTree(row.getPayload()).path("payload");
        assertThat(payload.path("conversationId").asString()).isEqualTo(handoff.getConversationId().toString());
        assertThat(payload.path("handoffId").asString()).isEqualTo(handoff.getId().toString());
        assertThat(handoff.getReason()).isEqualTo(CUSTOMER_REQUEST);
        assertThat(payload.path("reason").asString()).isEqualTo(CUSTOMER_REQUEST.name());
    }

    private void finishWithRetries(long id, String operator, ConversationStatus terminal) throws Exception {
        var auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var audit = new ListAppender<ILoggingEvent>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            var first = body(changeStatus(id, operator, terminal).andExpect(status().isOk())
                .andExpect(jsonPath("$.dataBody.conversation.status.code").value(terminal.name()))
                .andExpect(jsonPath("$.dataBody.events[2].kind.code").value("STATUS_CHANGED")));
            assertThat(body(changeStatus(id, operator, terminal).andExpect(status().isOk()))).isEqualTo(first);
            changeStatus(id, operator, terminal == RESOLVED ? CLOSED : RESOLVED).andExpect(status().isConflict())
                .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_020"));
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
        assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage)
            .containsExactly(auditLine("CONVERSATION_STATUS_CHANGE", id, "SUCCESS"), auditLine("CONVERSATION_STATUS_CHANGE", id, "SUCCESS"),
                auditLine("CONVERSATION_STATUS_CHANGE", id, "FAILURE"));
    }

    private List<Tuple> outboxSnapshot(long id) {
        return outboxRows(id).stream().map(row -> tuple(row.getId(), row.getEventType(), row.getPayload(), row.getVersion(), row.getPublishedAt())).toList();
    }

    private List<OutboxEntity> outboxRows(long id) {
        return outbox.findAll(Sort.by("id")).stream().filter(row -> row.getAggregateId().equals(Long.toString(id))).toList();
    }

    private JsonNode open(String owner, String locale) throws Exception {
        return body(postOpen(owner, locale).andExpect(status().isOk()));
    }

    private ResultActions postOpen(String owner, String locale) throws Exception {
        return mvc.perform(post(CUSTOMER_PATH).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
            .content(json.createObjectNode().put("locale", locale).toString()));
    }

    private ResultActions requestHandoff(long id, String owner) throws Exception {
        return mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header("Authorization", owner));
    }

    private ResultActions cancelHandoff(long id, String owner) throws Exception {
        return mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff/cancel", id).header("Authorization", owner));
    }

    private ResultActions assign(long id, String operator) throws Exception {
        return mvc.perform(post(ADMIN_PATH + "/assign", id).header("Authorization", operator));
    }

    private ResultActions sendReply(long id, String operator, String key, String content) throws Exception {
        return mvc.perform(post(ADMIN_PATH + "/messages", id).header("Authorization", operator).header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content(json.createObjectNode().put("content", content).toString()));
    }

    private ResultActions append(long id, String owner, String key, String content) throws Exception {
        return mvc.perform(post(CUSTOMER_PATH + "/{id}/messages", id).header("Authorization", owner).header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content(json.createObjectNode().put("content", content).toString()));
    }

    private ResultActions changeStatus(long id, String operator, ConversationStatus terminal) throws Exception {
        return mvc.perform(patch(ADMIN_PATH + "/status", id).header("Authorization", operator)
            .contentType(MediaType.APPLICATION_JSON).content(json.createObjectNode().put("status", terminal.name()).toString()));
    }

    private JsonNode body(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsByteArray()).path("dataBody");
    }

    private static long id(JsonNode body) {
        return Long.parseLong(body.path("id").asString());
    }

    private static String bearer(long id, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(id, role).tokenValue();
    }

    private static String auditLine(String action, long id, String result) {
        return "action=" + action + " actorMemberId=" + OPERATOR_ID + " target=conversation:" + id + " result=" + result;
    }

    public static class FollowUpInsertProbe implements StatementInspector {

        private static final ThreadLocal<CyclicBarrier> BEFORE_INSERT = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            var inserts = BEFORE_INSERT.get();
            if (inserts != null && sql.startsWith("insert into support.support_conversation ")) {
                BEFORE_INSERT.remove();
                // 두 요청이 열린 대화가 없다고 읽고 INSERT에 도달할 때까지 SQL 실행을 멈춘다.
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).as("HTTP request has an active transaction").isTrue();
                try {
                    inserts.await(10, SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted while waiting for both conversation inserts", exception);
                } catch (BrokenBarrierException | TimeoutException exception) {
                    throw new AssertionError("Both HTTP requests must reach the conversation INSERT", exception);
                }
            }
            return sql;
        }
    }
}
