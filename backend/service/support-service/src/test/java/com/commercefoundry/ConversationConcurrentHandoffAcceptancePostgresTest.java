package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType.ADMIN;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.ASSIGNED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.HANDOFF_REQUESTED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
    private static final String ASSIGN_PATH = "/api/v1/admin/support/conversations/{id}/assign";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationEventRepository events;
    @Autowired private OutboxRepository outbox;

    @Test
    void onlyOneOperatorAcceptsTheSameHandoffAndTheStaleHttpRequestReturnsConflict() throws Exception {
        long id = requestHandoff();
        var waiting = conversations.findById(id).orElseThrow();
        assertThat(waiting.getStatus()).isEqualTo(WAITING_AGENT);
        var initialEvents = events.findByConversationIdOrderByIdAsc(id);
        assertThat(initialEvents).extracting(ConversationEventEntity::getKind).containsExactly(HANDOFF_REQUESTED);
        var handoff = initialEvents.getFirst();
        var initialOutbox = outbox.findAll();
        assertThat(initialOutbox).singleElement().satisfies(row -> {
            assertThat(row.getAggregateId()).isEqualTo(Long.toString(id));
            assertThat(row.getEventType()).isEqualTo("conversation-handoff-requested");
            var payload = json.readTree(row.getPayload()).path("payload");
            assertThat(payload.path("handoffId").asString()).isEqualTo(Long.toString(handoff.getId()));
        });
        var notice = initialOutbox.getFirst();

        var auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var audit = new ListAppender<ILoggingEvent>();
        audit.start();
        auditLogger.addAppender(audit);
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

            assign(id, FIRST_OPERATOR).andExpect(status().isConflict())
                .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_021"));
            assertThat(AssignmentSqlProbe.BEFORE_UPDATE.get()).as("첫 HTTP 요청의 버전 UPDATE를 가로챘다").isNull();
        } finally {
            AssignmentSqlProbe.BEFORE_UPDATE.remove();
            auditLogger.detachAppender(audit);
            audit.stop();
        }

        var stored = conversations.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(HUMAN_ACTIVE);
        assertThat(stored.getAssigneeMemberId()).isEqualTo(SECOND_OPERATOR);
        assertThat(stored.getVersion()).isEqualTo(waiting.getVersion() + 1);
        assertThat(events.findByConversationIdOrderByIdAsc(id)).satisfiesExactly(
            event -> {
                assertThat(event.getId()).isEqualTo(handoff.getId());
                assertThat(event.getKind()).isEqualTo(HANDOFF_REQUESTED);
            },
            event -> {
                assertThat(event.getKind()).isEqualTo(ASSIGNED);
                assertThat(event.getFromStatus()).isEqualTo(WAITING_AGENT);
                assertThat(event.getToStatus()).isEqualTo(HUMAN_ACTIVE);
                assertThat(event.getActorType()).isEqualTo(ADMIN);
                assertThat(event.getActorMemberId()).isEqualTo(SECOND_OPERATOR);
                assertThat(event.getAssigneeMemberId()).isEqualTo(SECOND_OPERATOR);
            });
        assertThat(outbox.findAll()).extracting(OutboxEntity::getId, OutboxEntity::getAggregateId, OutboxEntity::getEventType,
                OutboxEntity::getPayload, OutboxEntity::getVersion, OutboxEntity::getPublishedAt)
            .containsExactly(tuple(notice.getId(), notice.getAggregateId(), notice.getEventType(), notice.getPayload(), notice.getVersion(), null));
        assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage)
            .containsExactly(auditLine(SECOND_OPERATOR, id, "SUCCESS"), auditLine(FIRST_OPERATOR, id, "FAILURE"));
    }

    private long requestHandoff() throws Exception {
        String customer = bearer(CUSTOMER, MemberRole.CUSTOMER);
        var created = mvc.perform(post(CUSTOMER_PATH).header("Authorization", customer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andReturn();
        long id = Long.parseLong(json.readTree(created.getResponse().getContentAsByteArray()).path("dataBody").path("id").asString());
        mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header("Authorization", customer))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value(WAITING_AGENT.name()));
        return id;
    }

    private ResultActions assign(long id, long operator) throws Exception {
        return mvc.perform(post(ASSIGN_PATH, id).header("Authorization", bearer(operator, MemberRole.MANAGER)));
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }

    private static String auditLine(long actor, long id, String result) {
        return "action=CONVERSATION_ASSIGN actorMemberId=" + actor + " target=conversation:" + id + " result=" + result;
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
