package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType.ADMIN;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.ASSIGNED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static org.assertj.core.api.Assertions.assertThat;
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
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.port.out.SupportAssignmentEligibilityPort;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "support.ai.enabled=false", "ai.enabled=false", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationReassignmentVisibilityPostgresTest {

    private static final String CUSTOMER_PATH = "/api/v1/support/conversations";
    private static final String ADMIN_PATH = "/api/v1/admin/support/conversations";
    private static final long CUSTOMER = 471_610_001L;
    private static final long PREVIOUS_AGENT = 471_610_002L;
    private static final long NEXT_AGENT = 471_610_003L;
    private static final long DISPATCHER = 471_610_004L;
    private static final long READ_ONLY_OPERATOR = 471_610_005L;
    private static final String FIRST_KEY = "00000000-0000-4000-8000-000000471001";
    private static final String REFUSED_KEY = "00000000-0000-4000-8000-000000471002";
    private static final String NEXT_KEY = "00000000-0000-4000-8000-000000471003";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private ConversationEventRepository events;
    @Autowired private MessageRepository messages;
    @MockitoBean private SupportAssignmentEligibilityPort eligibility;

    @Test
    void reassignmentMovesMyQueueAndReplyPermissionWhileBothAgentsCanReadHistory() throws Exception {
        String previous = bearer(PREVIOUS_AGENT, MemberRole.MANAGER);
        String next = bearer(NEXT_AGENT, MemberRole.MANAGER);
        String dispatcher = bearer(DISPATCHER, MemberRole.OWNER);
        String staff = bearer(READ_ONLY_OPERATOR, MemberRole.STAFF);
        long id = openAssignedConversation(previous);
        reply(id, previous, FIRST_KEY, "Initial reply.").andExpect(status().isOk());
        var before = events.findByConversationIdOrderByIdAsc(id);
        assertThat(before).hasSize(2);
        when(eligibility.isEligible(NEXT_AGENT)).thenReturn(true);

        var auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var audit = new ListAppender<ILoggingEvent>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            assertMyQueue(previous, Long.toString(id));
            assertMyQueue(next);

            reassign(id, staff).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.dataHeader.resultCode").value("SECURITY_005"));
            assertMyQueue(previous, Long.toString(id));
            assertMyQueue(next);

            var assigned = body(reassign(id, dispatcher));
            assertMyQueue(previous);
            assertMyQueue(next, Long.toString(id));
            assertThat(body(mvc.perform(get(ADMIN_PATH + "/{id}", id).header("Authorization", previous)))).isEqualTo(assigned);
            assertThat(body(mvc.perform(get(ADMIN_PATH + "/{id}", id).header("Authorization", next)))).isEqualTo(assigned);
            assertThat(assigned.at("/conversation/status/code").asString()).isEqualTo(HUMAN_ACTIVE.name());
            assertThat(assigned.at("/conversation/assigneeMemberId").asString()).isEqualTo(Long.toString(NEXT_AGENT));
            assertThat(assigned.path("events")).hasSize(3);
            assertThat(assigned.at("/events/1/assigneeMemberId").asString()).isEqualTo(Long.toString(PREVIOUS_AGENT));
            assertThat(assigned.at("/events/2/actorMemberId").asString()).isEqualTo(Long.toString(DISPATCHER));
            assertThat(assigned.at("/events/2/assigneeMemberId").asString()).isEqualTo(Long.toString(NEXT_AGENT));

            reply(id, previous, REFUSED_KEY, "Refused reply.").andExpect(status().isConflict())
                .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_023"));
            assertThat(messages.findByConversationIdAndClientMessageId(id, REFUSED_KEY)).isEmpty();
            reply(id, next, NEXT_KEY, "Current reply.").andExpect(status().isOk())
                .andExpect(jsonPath("$.dataBody.seq").value(2));
            assertThat(messages.findByConversationIdAndClientMessageId(id, NEXT_KEY).orElseThrow().getAuthorMemberId()).isEqualTo(NEXT_AGENT);

            var previousMessages = body(mvc.perform(get(ADMIN_PATH + "/{id}/messages", id).header("Authorization", previous)));
            var nextMessages = body(mvc.perform(get(ADMIN_PATH + "/{id}/messages", id).header("Authorization", next)));
            assertThat(previousMessages).isEqualTo(nextMessages);
            assertThat(nextMessages.path("messages")).hasSize(2);
            assertThat(nextMessages.at("/messages/0/content").asString()).isEqualTo("Initial reply.");
            assertThat(nextMessages.at("/messages/1/content").asString()).isEqualTo("Current reply.");
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }

        var stored = events.findByConversationIdOrderByIdAsc(id);
        assertThat(stored).hasSize(3);
        assertThat(stored.subList(0, 2)).usingRecursiveComparison().isEqualTo(before);
        assertThat(stored.getLast()).extracting(ConversationEventEntity::getKind, ConversationEventEntity::getFromStatus,
            ConversationEventEntity::getToStatus, ConversationEventEntity::getActorType,
            ConversationEventEntity::getActorMemberId, ConversationEventEntity::getAssigneeMemberId)
            .containsExactly(ASSIGNED, HUMAN_ACTIVE, HUMAN_ACTIVE, ADMIN, DISPATCHER, NEXT_AGENT);
        verify(eligibility).isEligible(NEXT_AGENT);
        verifyNoMoreInteractions(eligibility);
        assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
            "action=ADMIN_ACCESS_DENIED actorMemberId=" + READ_ONLY_OPERATOR + " target=admin-api?method=POST&resource=support result=FAILURE",
            auditLine("CONVERSATION_ASSIGN", DISPATCHER, id, "SUCCESS"),
            auditLine("CONVERSATION_MESSAGE_SEND", PREVIOUS_AGENT, id, "FAILURE"),
            auditLine("CONVERSATION_MESSAGE_SEND", NEXT_AGENT, id, "SUCCESS"));
    }

    private long openAssignedConversation(String agent) throws Exception {
        String customer = bearer(CUSTOMER, MemberRole.CUSTOMER);
        long id = Long.parseLong(body(mvc.perform(post(CUSTOMER_PATH).header("Authorization", customer)
            .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))).path("id").asString());
        mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header("Authorization", customer)).andExpect(status().isOk());
        mvc.perform(post(ADMIN_PATH + "/{id}/assign", id).header("Authorization", agent)).andExpect(status().isOk());
        return id;
    }

    private void assertMyQueue(String agent, String... expectedIds) throws Exception {
        var page = body(mvc.perform(get(ADMIN_PATH).header("Authorization", agent)
            .param("status", "HUMAN_ACTIVE").param("assignee", "ME")));
        assertThat(page.path("totalElements").asLong()).isEqualTo(expectedIds.length);
        assertThat(page.path("contents")).extracting(row -> row.path("id").asString())
            .containsExactly(expectedIds);
    }

    private ResultActions reassign(long id, String operator) throws Exception {
        return mvc.perform(post(ADMIN_PATH + "/{id}/assign", id).header("Authorization", operator)
            .contentType(MediaType.APPLICATION_JSON).content("{\"assigneeMemberId\":\"" + NEXT_AGENT + "\"}"));
    }

    private ResultActions reply(long id, String operator, String key, String content) throws Exception {
        return mvc.perform(post(ADMIN_PATH + "/{id}/messages", id).header("Authorization", operator)
            .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
            .content(json.createObjectNode().put("content", content).toString()));
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("dataBody");
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }

    private static String auditLine(String action, long actor, long id, String result) {
        return "action=" + action + " actorMemberId=" + actor + " target=conversation:" + id + " result=" + result;
    }
}
