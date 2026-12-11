package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=false", "ai.enabled=false", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationAgentQueueHandoffProjectionPostgresTest {
    private static final String CUSTOMER_PATH = "/api/v1/support/conversations";
    private static final String ADMIN_PATH = "/api/v1/admin/support/conversations";
    private static final long CUSTOMER = 471_621_001L;
    private static final long AGENT = 471_621_002L;
    private static final long STAFF = 471_621_003L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;

    @Test
    void committedResolutionMovesTheAssignedConversationToTheResolvedListAndKeepsItsHandoff() throws Exception {
        String customer = bearer(CUSTOMER, MemberRole.CUSTOMER);
        String agent = bearer(AGENT, MemberRole.MANAGER);
        String staff = bearer(STAFF, MemberRole.STAFF);
        long id = Long.parseLong(body(mvc.perform(post(CUSTOMER_PATH).header(HttpHeaders.AUTHORIZATION, customer)
            .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))).path("id").asString());
        mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header(HttpHeaders.AUTHORIZATION, customer)).andExpect(status().isOk());

        JsonNode waiting = detail(id, staff);
        JsonNode waitingSummary = waiting.path("conversation");
        assertOnlyListedSummary(waitingList(staff), waitingSummary);
        assertThat(waitingSummary.path("id").asString()).isEqualTo(Long.toString(id));
        assertThat(waitingSummary.at("/status/code").asString()).isEqualTo(WAITING_AGENT.name());
        assertThat(waitingSummary.at("/handoffReason/code").asString()).isEqualTo("CUSTOMER_REQUEST");
        assertThat(waitingSummary.path("assigneeMemberId").isNull()).isTrue();
        assertThat(waiting.path("events")).hasSize(1);
        assertThat(waiting.at("/events/0/kind/code").asString()).isEqualTo("HANDOFF_REQUESTED");
        assertThat(waitingSummary.path("handoffRequestedAt").asString()).isNotBlank();
        assertThat(waiting.at("/events/0/occurredAt")).isEqualTo(waitingSummary.path("handoffRequestedAt"));

        mvc.perform(post(ADMIN_PATH + "/{id}/assign", id).header(HttpHeaders.AUTHORIZATION, agent)).andExpect(status().isOk());
        JsonNode assigned = detail(id, staff);
        assertOnlyListedSummary(myList(HUMAN_ACTIVE, agent), assigned.path("conversation"));
        assertThat(assigned.at("/conversation/status/code").asString()).isEqualTo(HUMAN_ACTIVE.name());
        assertThat(assigned.at("/conversation/assigneeMemberId").asString()).isEqualTo(Long.toString(AGENT));
        assertThat(assigned.at("/conversation/handoffReason")).isEqualTo(waitingSummary.path("handoffReason"));
        assertThat(assigned.at("/conversation/handoffRequestedAt")).isEqualTo(waitingSummary.path("handoffRequestedAt"));
        assertEmptyList(waitingList(staff));
        assertEmptyList(myList(RESOLVED, agent));
        assertThat(assigned.path("events")).hasSize(2);
        assertThat(assigned.at("/events/1/kind/code").asString()).isEqualTo("ASSIGNED");

        mvc.perform(patch(ADMIN_PATH + "/{id}/status", id).header(HttpHeaders.AUTHORIZATION, agent)
            .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}")).andExpect(status().isOk());

        JsonNode resolved = detail(id, staff);
        var resolvedSummary = resolved.path("conversation");
        assertOnlyListedSummary(body(mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION, staff).param("status", RESOLVED.name()))),
            resolvedSummary);
        assertOnlyListedSummary(myList(RESOLVED, agent), resolvedSummary);
        assertEmptyList(myList(RESOLVED, staff));
        assertEmptyList(myList(HUMAN_ACTIVE, agent));
        assertEmptyList(waitingList(staff));
        assertThat(resolvedSummary.path("id").asString()).isEqualTo(Long.toString(id));
        assertThat(resolvedSummary.at("/status/code").asString()).isEqualTo(RESOLVED.name());
        assertThat(resolvedSummary.path("assigneeMemberId").asString()).isEqualTo(Long.toString(AGENT));
        assertThat(resolvedSummary.path("handoffReason")).isEqualTo(waitingSummary.path("handoffReason"));
        assertThat(resolvedSummary.path("handoffRequestedAt")).isEqualTo(waitingSummary.path("handoffRequestedAt"));

        assertThat(resolved.path("events")).hasSize(3);
        assertThat(resolved.at("/events/0")).isEqualTo(waiting.at("/events/0"));
        assertThat(resolved.at("/events/1")).isEqualTo(assigned.at("/events/1"));
        assertThat(resolved.at("/events/2/kind/code").asString()).isEqualTo("STATUS_CHANGED");
        assertThat(resolved.at("/events/2/fromStatus/code").asString()).isEqualTo(HUMAN_ACTIVE.name());
        assertThat(resolved.at("/events/2/toStatus/code").asString()).isEqualTo(RESOLVED.name());
    }

    private JsonNode detail(long id, String reader) throws Exception {
        return body(mvc.perform(get(ADMIN_PATH + "/{id}", id).header(HttpHeaders.AUTHORIZATION, reader)));
    }

    private JsonNode waitingList(String reader) throws Exception {
        return body(mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION, reader)));
    }

    private JsonNode myList(ConversationStatus state, String agent) throws Exception {
        return body(mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION, agent).param("status", state.name()).param("assignee", "ME")));
    }

    private static void assertOnlyListedSummary(JsonNode page, JsonNode summary) {
        assertThat(page.path("totalElements").asLong()).isOne();
        assertThat(page.path("contents")).containsExactly(summary);
    }

    private static void assertEmptyList(JsonNode page) {
        assertThat(page.path("totalElements").isIntegralNumber()).isTrue();
        assertThat(page.path("totalElements").asLong()).isZero();
        assertThat(page.path("contents").isArray()).isTrue();
        assertThat(page.path("contents")).isEmpty();
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("dataBody");
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }
}
