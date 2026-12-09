package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.AI;
import static com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType.CUSTOMER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAiMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.OrderStage;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.ShipmentState;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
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
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationAdminAiMessageReadPostgresTest {

    private static final long OWNER = TestTokens.MEMBER_ID + 211;
    private static final long OTHER_OWNER = OWNER + 1;
    private static final long OPERATOR = OWNER + 2;
    private static final long ORDER = 4_611_686_018_427_387_904L;
    private static final String QUESTION = "Track order " + ORDER;
    private static final String MASKED_QUESTION = "Track order [CARD]";
    private static final String SHIPMENT_ANSWER = "The confirmed shipment status is in transit.";
    private static final String ADMIN_PATH = "/api/v1/admin/support/conversations";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private ConversationInternalUseCase internalConversations;
    @Autowired private ConversationMessageInternalUseCase internalMessages;
    @Autowired private ConversationAiMessageInternalUseCase internalAi;
    @Autowired private ConversationWebUseCase customerConversations;
    @Autowired private MessageRepository messages;
    @MockitoBean private OwnedShipmentQueryPort shipments;

    @Test
    void adminReadPreservesItsDtoAndCursorWithoutExposingStoredAiMessages() throws Exception {
        long id = internalConversations.createForMember(OWNER, ConversationLocale.EN).id();
        long otherId = internalConversations.createForMember(OTHER_OWNER, ConversationLocale.EN).id();
        String staff = bearer(OPERATOR, MemberRole.STAFF);
        when(shipments.findOrder(ORDER, OWNER)).thenReturn(Optional.of(OrderStage.SHIPPING));
        when(shipments.findShipment(ORDER, OWNER)).thenReturn(Optional.of(ShipmentState.IN_TRANSIT));

        var first = customerConversations.appendWithFaq(id, OWNER, null, UUID.randomUUID().toString(), QUESTION, false);
        var shipment = messages.findByConversationIdAndSourceCustomerMessageId(id, Long.parseLong(first.id())).orElseThrow();
        var second = internalMessages.appendForMember(id, OWNER, UUID.randomUUID().toString(), "Contact reader@example.invalid");
        var internalAnswer = internalAi.appendAiForMember(id, OWNER, second.id(), "Internal feedback for reviewer@example.invalid");
        var savedInternal = messages.findById(internalAnswer.id()).orElseThrow();
        var other = internalMessages.appendForMember(otherId, OTHER_OWNER, UUID.randomUUID().toString(), "Different conversation");

        assertThat(shipment.getAuthorType()).isEqualTo(AI);
        assertThat(shipment.isShipmentAnswer()).isTrue();
        assertThat(shipment.getSeq()).isEqualTo(2);
        assertThat(savedInternal.getAuthorType()).isEqualTo(AI);
        assertThat(savedInternal.getSeq()).isEqualTo(4);
        assertThat(savedInternal.getContent()).isEqualTo("Internal feedback for [EMAIL]");
        assertThat(savedInternal.isShipmentAnswer()).isFalse();
        assertThat(savedInternal.getKnowledgeDocumentId()).isNull();
        assertThat(savedInternal.getKnowledgeRevisionNumber()).isNull();
        assertThat(customerConversations.messages(id, OWNER, null, 0, 10).messages())
            .extracting(message -> tuple(message.id(), message.authorType(), message.content()))
            .containsExactly(tuple(first.id(), CUSTOMER.name(), MASKED_QUESTION),
                tuple(Long.toString(shipment.getId()), AI.name(), SHIPMENT_ANSWER),
                tuple(Long.toString(second.id()), CUSTOMER.name(), "Contact [EMAIL]"));

        var firstPage = adminMessages(id, staff, 0);
        assertThat(firstPage.path("messages")).hasSize(1);
        assertAdminCustomerMessage(firstPage.path("messages").path(0), first.id(), 1, MASKED_QUESTION);
        assertAdminCursor(firstPage, true, 1, 4);

        var secondPage = adminMessages(id, staff, firstPage.path("nextCursor").asLong());
        assertThat(secondPage.path("messages")).hasSize(1);
        assertAdminCustomerMessage(secondPage.path("messages").path(0), Long.toString(second.id()), 3, "Contact [EMAIL]");
        assertAdminCursor(secondPage, false, 3, 4);

        var tail = adminMessages(id, staff, secondPage.path("nextCursor").asLong());
        assertThat(tail.path("messages")).isEmpty();
        assertAdminCursor(tail, false, 3, 4);

        var otherPage = adminMessages(otherId, staff, 0);
        assertThat(otherPage.path("messages")).hasSize(1);
        assertAdminCustomerMessage(otherPage.path("messages").path(0), Long.toString(other.id()), 1, "Different conversation");
        assertAdminCursor(otherPage, false, 1, 1);

        mvc.perform(get(ADMIN_PATH + "/{id}/messages", id).header("Authorization", bearer(OWNER, MemberRole.CUSTOMER)))
            .andExpect(status().isForbidden());
    }

    private JsonNode adminMessages(long id, String authorization, long cursor) throws Exception {
        var response = mvc.perform(get(ADMIN_PATH + "/{id}/messages", id).header("Authorization", authorization)
                .param("cursor", Long.toString(cursor)).param("size", "1"))
            .andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsString(StandardCharsets.UTF_8)).path("dataBody");
    }

    private static void assertAdminCursor(JsonNode page, boolean hasNext, long nextCursor, long lastSeq) {
        assertThat(page.propertyNames()).containsExactlyInAnyOrder("messages", "hasNext", "nextCursor", "lastSeq");
        assertThat(page.path("messages").isArray()).isTrue();
        assertThat(page.path("hasNext").isBoolean()).isTrue();
        assertThat(page.path("hasNext").asBoolean()).isEqualTo(hasNext);
        assertThat(page.path("nextCursor").isIntegralNumber()).isTrue();
        assertThat(page.path("nextCursor").asLong()).isEqualTo(nextCursor);
        assertThat(page.path("lastSeq").isIntegralNumber()).isTrue();
        assertThat(page.path("lastSeq").asLong()).isEqualTo(lastSeq);
    }

    private static void assertAdminCustomerMessage(JsonNode message, String id, long seq, String content) {
        assertThat(message.propertyNames()).containsExactlyInAnyOrder("id", "seq", "authorType", "content");
        assertThat(message.path("id").isString()).isTrue();
        assertThat(message.path("id").asString()).isEqualTo(id);
        assertThat(message.path("seq").isIntegralNumber()).isTrue();
        assertThat(message.path("seq").asLong()).isEqualTo(seq);
        var author = message.path("authorType");
        assertThat(author.propertyNames()).containsExactlyInAnyOrder("code", "name", "description");
        assertThat(author.path("code").asString()).isEqualTo("CUSTOMER");
        assertThat(author.path("name").asString()).isEqualTo("고객");
        assertThat(author.path("description").asString()).isEqualTo("고객");
        assertThat(message.path("content").asString()).isEqualTo(content);
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }
}
