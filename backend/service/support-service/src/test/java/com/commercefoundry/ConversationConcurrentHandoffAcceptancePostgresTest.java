package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType.ADMIN;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.ASSIGNED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.HANDOFF_REQUESTED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.global.messaging.OutboxEntity;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.ConversationConcurrentHandoffAcceptancePostgresTest$AssignmentSqlProbe",
    "support.ai.enabled=false", "ai.enabled=false", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationConcurrentHandoffAcceptancePostgresTest {

    private static final long CUSTOMER = 47101L;
    private static final long FIRST_OPERATOR = 47102L;
    private static final long SECOND_OPERATOR = 47103L;
    private static final String CUSTOMER_PATH = "/api/v1/support/conversations";
    private static final String ADMIN_PATH = "/api/v1/admin/support/conversations/{id}";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationEventRepository events;
    @Autowired private OutboxRepository outbox;

    @Test
    void rejectedTransitionsLeaveHistoryAndOutboxUnchangedAcrossTheAcceptanceRace() throws Exception {
        String customer = bearer(CUSTOMER, MemberRole.CUSTOMER);
        long id = openConversation(customer);
        var aiActive = storedTransition(id);
        assertThat(aiActive.conversation().getStatus()).isEqualTo(AI_ACTIVE);
        assertThat(aiActive.history()).isEmpty();
        assertThat(aiActive.outbox()).isEmpty();

        var auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var audit = new ListAppender<ILoggingEvent>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            assertConflict(assign(id, FIRST_OPERATOR), "SUPPORT_021");
            assertThat(storedTransition(id)).usingRecursiveComparison().isEqualTo(aiActive);

            mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value(WAITING_AGENT.name()));
            var waiting = storedTransition(id);
            assertThat(waiting.conversation().getStatus()).isEqualTo(WAITING_AGENT);
            assertThat(waiting.conversation().getVersion()).isEqualTo(aiActive.conversation().getVersion() + 1);
            assertThat(waiting.history()).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED);
            var handoff = waiting.history().getFirst();
            assertThat(waiting.outbox()).singleElement().satisfies(row -> {
                assertThat(row.getAggregateId()).isEqualTo(Long.toString(id));
                assertThat(row.getEventType()).isEqualTo("conversation-handoff-requested");
                assertThat(row.getPublishedAt()).isNull();
                var payload = json.readTree(row.getPayload()).path("payload");
                assertThat(payload.path("handoffId").asString()).isEqualTo(Long.toString(handoff.getId()));
            });

            assertConflict(mvc.perform(patch(ADMIN_PATH + "/status", id)
                .header("Authorization", bearer(FIRST_OPERATOR, MemberRole.MANAGER))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}")), "SUPPORT_020");
            assertThat(storedTransition(id)).usingRecursiveComparison().isEqualTo(waiting);

            competeForAcceptance(id);
            var accepted = storedTransition(id);
            assertThat(accepted.conversation().getStatus()).isEqualTo(HUMAN_ACTIVE);
            assertThat(accepted.conversation().getAssigneeMemberId()).isEqualTo(SECOND_OPERATOR);
            assertThat(accepted.conversation().getVersion()).isEqualTo(waiting.conversation().getVersion() + 1);
            assertThat(accepted.history()).satisfiesExactly(
                event -> assertThat(event).usingRecursiveComparison().isEqualTo(handoff),
                event -> {
                    assertThat(event.getKind()).isEqualTo(ASSIGNED);
                    assertThat(event.getFromStatus()).isEqualTo(WAITING_AGENT);
                    assertThat(event.getToStatus()).isEqualTo(HUMAN_ACTIVE);
                    assertThat(event.getActorType()).isEqualTo(ADMIN);
                    assertThat(event.getActorMemberId()).isEqualTo(SECOND_OPERATOR);
                    assertThat(event.getAssigneeMemberId()).isEqualTo(SECOND_OPERATOR);
                });
            assertThat(accepted.outbox()).usingRecursiveComparison().isEqualTo(waiting.outbox());

            int auditCountBeforeRetry = audit.list.size();
            assertConflict(assign(id, FIRST_OPERATOR), "SUPPORT_021");
            assertThat(storedTransition(id)).usingRecursiveComparison().isEqualTo(accepted);
            assertThat(audit.list.subList(auditCountBeforeRetry, audit.list.size()))
                .extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly(auditLine("CONVERSATION_ASSIGN", FIRST_OPERATOR, id, "FAILURE"));

            assertConflict(mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff/cancel", id)
                .header("Authorization", customer)), "SUPPORT_020");
            assertThat(storedTransition(id)).usingRecursiveComparison().isEqualTo(accepted);
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }

        assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
            auditLine("CONVERSATION_ASSIGN", FIRST_OPERATOR, id, "FAILURE"),
            auditLine("CONVERSATION_STATUS_CHANGE", FIRST_OPERATOR, id, "FAILURE"),
            auditLine("CONVERSATION_ASSIGN", SECOND_OPERATOR, id, "SUCCESS"),
            auditLine("CONVERSATION_ASSIGN", FIRST_OPERATOR, id, "FAILURE"),
            auditLine("CONVERSATION_ASSIGN", FIRST_OPERATOR, id, "FAILURE"));
    }

    private void competeForAcceptance(long id) throws Exception {
        try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
            AssignmentSqlProbe.BEFORE_UPDATE.set(() -> {
                // 첫 요청이 읽은 버전으로 UPDATE하기 전에 두 번째 HTTP 요청을 별도 트랜잭션에서 커밋한다.
                var winner = requests.submit(() -> assign(id, SECOND_OPERATOR)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.dataBody.conversation.status.code").value(HUMAN_ACTIVE.name()))
                    .andExpect(jsonPath("$.dataBody.conversation.assigneeMemberId").value(Long.toString(SECOND_OPERATOR)))
                    .andReturn());
                try {
                    assertThat(winner).succeedsWithin(10, SECONDS);
                } finally {
                    winner.cancel(true);
                }
            });

            assertConflict(assign(id, FIRST_OPERATOR), "SUPPORT_021");
            assertThat(AssignmentSqlProbe.BEFORE_UPDATE.get()).as("첫 HTTP 요청의 버전 UPDATE를 가로챘다").isNull();
        } finally {
            AssignmentSqlProbe.BEFORE_UPDATE.remove();
        }
    }

    private StoredTransition storedTransition(long id) {
        return new StoredTransition(conversations.findById(id).orElseThrow(), events.findByConversationIdOrderByIdAsc(id), outbox.findAll());
    }

    private record StoredTransition(ConversationEntity conversation, List<ConversationEventEntity> history, List<OutboxEntity> outbox) {}

    private long openConversation(String customer) throws Exception {
        var created = mvc.perform(post(CUSTOMER_PATH).header("Authorization", customer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andReturn();
        return Long.parseLong(json.readTree(created.getResponse().getContentAsByteArray()).path("dataBody").path("id").asString());
    }

    private ResultActions assign(long id, long operator) throws Exception {
        return mvc.perform(post(ADMIN_PATH + "/assign", id).header("Authorization", bearer(operator, MemberRole.MANAGER)));
    }

    private static void assertConflict(ResultActions request, String code) throws Exception {
        request.andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value(code));
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }

    private static String auditLine(String action, long actor, long id, String result) {
        return "action=" + action + " actorMemberId=" + actor + " target=conversation:" + id + " result=" + result;
    }

    public static class AssignmentSqlProbe implements StatementInspector {

        private static final ThreadLocal<Runnable> BEFORE_UPDATE = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            var callback = BEFORE_UPDATE.get();
            if (callback != null && sql.startsWith("update support.support_conversation set ") && sql.contains(" and version=?")) {
                BEFORE_UPDATE.remove();
                callback.run();
            }
            return sql;
        }
    }
}
