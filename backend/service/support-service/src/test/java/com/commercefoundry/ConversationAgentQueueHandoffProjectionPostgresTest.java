package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind.HANDOFF_REQUESTED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason.CUSTOMER_REQUEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationEventRepository conversationEvents;

    @ParameterizedTest
    @CsvSource({"CUSTOMER_REQUEST, CUSTOMER, 0", "AI_DECISION, SYSTEM, 10"})
    void committedResolutionMovesEachHandoffSourceToTheResolvedListAndPreservesItsHistory(
        HandoffReason reason, ConversationActorType actorType, long memberOffset
    ) throws Exception {
        long customerId = CUSTOMER + memberOffset;
        long agentId = AGENT + memberOffset;
        String customer = bearer(customerId, MemberRole.CUSTOMER);
        String agent = bearer(agentId, MemberRole.MANAGER);
        String staff = bearer(STAFF, MemberRole.STAFF);
        long id = Long.parseLong(body(mvc.perform(post(CUSTOMER_PATH).header(HttpHeaders.AUTHORIZATION, customer)
            .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))).path("id").asString());
        requestHandoff(id, customer, reason);

        var storedConversation = conversations.findById(id).orElseThrow();
        assertThat(storedConversation.getStatus()).isEqualTo(WAITING_AGENT);
        assertThat(storedConversation.getHandoffReason()).isEqualTo(reason);
        var storedEvents = conversationEvents.findByConversationIdOrderByIdAsc(id);
        assertThat(storedEvents).hasSize(1);
        var storedHandoff = storedEvents.getFirst();
        assertThat(storedHandoff.getKind()).isEqualTo(HANDOFF_REQUESTED);
        assertThat(storedHandoff.getFromStatus()).isEqualTo(AI_ACTIVE);
        assertThat(storedHandoff.getToStatus()).isEqualTo(WAITING_AGENT);
        assertThat(storedHandoff.getActorType()).isEqualTo(actorType);
        Long actorMemberId = actorType == ConversationActorType.CUSTOMER ? customerId : null;
        assertThat(storedHandoff.getActorMemberId()).isEqualTo(actorMemberId);
        assertThat(storedHandoff.getReason()).isEqualTo(reason);
        assertThat(storedHandoff.getOccurredAt()).isEqualTo(storedConversation.getHandoffRequestedAt());

        JsonNode waiting = detail(id, staff);
        JsonNode waitingSummary = waiting.path("conversation");
        assertOnlyListedSummary(waitingList(staff), waitingSummary);
        assertThat(waitingSummary.path("id").asString()).isEqualTo(Long.toString(id));
        assertThat(waitingSummary.at("/status/code").asString()).isEqualTo(storedConversation.getStatus().name());
        assertThat(waitingSummary.at("/handoffReason/code").asString()).isEqualTo(storedConversation.getHandoffReason().name());
        assertThat(waitingSummary.path("assigneeMemberId").isNull()).isTrue();
        assertThat(Instant.parse(waitingSummary.path("handoffRequestedAt").asString())).isEqualTo(storedConversation.getHandoffRequestedAt());
        assertThat(waiting.path("events")).hasSize(1);
        JsonNode waitingHandoff = waiting.at("/events/0");
        assertThat(waitingHandoff.at("/kind/code").asString()).isEqualTo(storedHandoff.getKind().name());
        assertThat(waitingHandoff.at("/fromStatus/code").asString()).isEqualTo(storedHandoff.getFromStatus().name());
        assertThat(waitingHandoff.at("/toStatus/code").asString()).isEqualTo(storedHandoff.getToStatus().name());
        assertThat(waitingHandoff.at("/actorType/code").asString()).isEqualTo(storedHandoff.getActorType().name());
        assertThat(waitingHandoff.path("actorMemberId")).isEqualTo(json.valueToTree(Objects.toString(storedHandoff.getActorMemberId(), null)));
        assertThat(waitingHandoff.path("reason")).isEqualTo(waitingSummary.path("handoffReason"));
        assertThat(waitingHandoff.path("occurredAt")).isEqualTo(waitingSummary.path("handoffRequestedAt"));

        mvc.perform(post(ADMIN_PATH + "/{id}/assign", id).header(HttpHeaders.AUTHORIZATION, agent)).andExpect(status().isOk());
        JsonNode assigned = detail(id, staff);
        assertOnlyListedSummary(myList(HUMAN_ACTIVE, agent), assigned.path("conversation"));
        assertThat(assigned.at("/conversation/status/code").asString()).isEqualTo(HUMAN_ACTIVE.name());
        assertThat(assigned.at("/conversation/assigneeMemberId").asString()).isEqualTo(Long.toString(agentId));
        assertThat(assigned.at("/conversation/handoffReason")).isEqualTo(waitingSummary.path("handoffReason"));
        assertThat(assigned.at("/conversation/handoffRequestedAt")).isEqualTo(waitingSummary.path("handoffRequestedAt"));
        assertEmptyList(waitingList(staff));
        assertEmptyList(myList(RESOLVED, agent));
        assertThat(assigned.path("events")).hasSize(2);
        assertThat(assigned.at("/events/0")).isEqualTo(waitingHandoff);
        assertThat(assigned.at("/events/1/kind/code").asString()).isEqualTo("ASSIGNED");
        JsonNode previousResolvedPage = resolvedList(staff);

        mvc.perform(patch(ADMIN_PATH + "/{id}/status", id).header(HttpHeaders.AUTHORIZATION, agent)
            .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}")).andExpect(status().isOk());

        JsonNode resolved = detail(id, staff);
        var resolvedSummary = resolved.path("conversation");
        JsonNode resolvedPage = resolvedList(staff);
        assertThat(resolvedPage.path("totalElements").asLong()).isEqualTo(previousResolvedPage.path("totalElements").asLong() + 1);
        assertThat(resolvedPage.path("contents")).hasSize(previousResolvedPage.path("contents").size() + 1)
            .containsAll(previousResolvedPage.path("contents")).containsOnlyOnce(resolvedSummary);
        assertOnlyListedSummary(myList(RESOLVED, agent), resolvedSummary);
        assertEmptyList(myList(RESOLVED, staff));
        assertEmptyList(myList(HUMAN_ACTIVE, agent));
        assertEmptyList(waitingList(staff));
        assertThat(resolvedSummary.path("id").asString()).isEqualTo(Long.toString(id));
        assertThat(resolvedSummary.at("/status/code").asString()).isEqualTo(RESOLVED.name());
        assertThat(resolvedSummary.path("assigneeMemberId").asString()).isEqualTo(Long.toString(agentId));
        assertThat(resolvedSummary.path("handoffReason")).isEqualTo(waitingSummary.path("handoffReason"));
        assertThat(resolvedSummary.path("handoffRequestedAt")).isEqualTo(waitingSummary.path("handoffRequestedAt"));

        assertThat(resolved.path("events")).hasSize(3);
        assertThat(resolved.at("/events/0")).isEqualTo(waitingHandoff);
        assertThat(resolved.at("/events/1")).isEqualTo(assigned.at("/events/1"));
        assertThat(resolved.at("/events/2/kind/code").asString()).isEqualTo("STATUS_CHANGED");
        assertThat(resolved.at("/events/2/fromStatus/code").asString()).isEqualTo(HUMAN_ACTIVE.name());
        assertThat(resolved.at("/events/2/toStatus/code").asString()).isEqualTo(RESOLVED.name());
    }

    private void requestHandoff(long id, String customer, HandoffReason reason) throws Exception {
        if (reason == CUSTOMER_REQUEST) {
            mvc.perform(post(CUSTOMER_PATH + "/{id}/handoff", id).header(HttpHeaders.AUTHORIZATION, customer)).andExpect(status().isOk());
            return;
        }

        mvc.perform(post(CUSTOMER_PATH + "/{id}/messages", id).header(HttpHeaders.AUTHORIZATION, customer)
            .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"content\":\"환불을 받을 수 있나요? 환불을 승인해 주세요.\"}")).andExpect(status().isOk());
    }

    private JsonNode detail(long id, String reader) throws Exception {
        return body(mvc.perform(get(ADMIN_PATH + "/{id}", id).header(HttpHeaders.AUTHORIZATION, reader)));
    }

    private JsonNode waitingList(String reader) throws Exception {
        return body(mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION, reader)));
    }

    private JsonNode resolvedList(String reader) throws Exception {
        return body(mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION, reader).param("status", RESOLVED.name())));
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
