package com.commercefoundry;

import static java.time.temporal.ChronoUnit.MICROS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.guestsession.application.port.in.GuestSessionInternalUseCase;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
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
class ConversationPublicPrivacyPostgresTest {

    private static final Instant ISSUED_AT = Instant.parse("2026-12-01T00:00:00Z");
    private static final long MEMBER_ID = 470_001_001L;
    private static final long OPERATOR_ID = 470_001_002L;
    private static final String CONVERSATIONS = "/api/v1/support/conversations";
    private static final String ADMIN_CONVERSATIONS = "/api/v1/admin/support/conversations";
    private static final String GUEST_TOKEN = "X-Support-Guest-Token";
    private static final String FIRST_PAGE = "/messages?cursor=0&size=1";
    private static final String NEXT_PAGE = "/messages?cursor=1&size=1";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private GuestSessionInternalUseCase guests;
    @Autowired private ConversationRepository conversations;
    @Autowired private MessageRepository messages;
    @MockitoBean private Clock clock;

    @BeforeEach
    void setClock() {
        when(clock.instant()).thenReturn(ISSUED_AT);
    }

    @Test
    void publicReadsSeparateOwnersAndReturnOnlyTheStoredMaskedMessage() throws Exception {
        var member = bearer(MEMBER_ID, MemberRole.CUSTOMER);
        var guest = issueGuest();
        var guestHeaders = guestHeaders(guest.token());
        var guestSession = guests.resolve(guest.token());
        long memberConversation = openConversation(member);
        long guestConversation = openConversation(guestHeaders);
        String memberKey = "00000000-0000-4000-8000-000000000470";
        String guestKey = "00000000-0000-4000-8000-000000000471";
        String operatorKey = "00000000-0000-4000-8000-000000000474";
        String memberRaw = "member-synthetic@example.invalid";
        String guestRaw = "guest-synthetic@example.invalid";
        String operatorRaw = "operator-synthetic@example.invalid";
        append(CONVERSATIONS, memberConversation, member, memberKey, "member " + memberRaw);
        append(CONVERSATIONS, guestConversation, guestHeaders, guestKey, "guest " + guestRaw);
        var operator = bearer(OPERATOR_ID, MemberRole.MANAGER);
        mvc.perform(post(CONVERSATIONS + "/{id}/handoff", memberConversation).headers(member)).andExpect(status().isOk());
        mvc.perform(post(ADMIN_CONVERSATIONS + "/{id}/assign", memberConversation).headers(operator)).andExpect(status().isOk());
        append(ADMIN_CONVERSATIONS, memberConversation, operator, operatorKey, "operator " + operatorRaw);

        var memberRow = messages.findByConversationIdAndClientMessageId(memberConversation, memberKey).orElseThrow();
        var guestRow = messages.findByConversationIdAndClientMessageId(guestConversation, guestKey).orElseThrow();
        var operatorRow = messages.findByConversationIdAndClientMessageId(memberConversation, operatorKey).orElseThrow();
        assertThat(memberRow.getAuthorMemberId()).isEqualTo(MEMBER_ID);
        assertThat(guestRow.getAuthorGuestSessionId()).isEqualTo(guestSession.id());
        assertThat(conversations.findById(memberConversation).orElseThrow().getAssigneeMemberId()).isEqualTo(OPERATOR_ID);
        assertThat(operatorRow.getAuthorMemberId()).isEqualTo(OPERATOR_ID);
        assertThat(memberRow.getContent()).isEqualTo("member [EMAIL]");
        assertThat(guestRow.getContent()).isEqualTo("guest [EMAIL]");
        assertThat(operatorRow.getContent()).isEqualTo("operator [EMAIL]");

        var both = bearer(MEMBER_ID, MemberRole.CUSTOMER);
        both.set(GUEST_TOKEN, guest.token());
        assertDetail(memberConversation, both, Long.toString(MEMBER_ID), Long.toString(OPERATOR_ID), guest.token());
        assertDetail(guestConversation, guestHeaders, Long.toString(guestSession.id()), guest.token());
        assertHistory(memberConversation, FIRST_PAGE, both, memberRow, memberRaw, memberKey, Long.toString(MEMBER_ID), guest.token());
        assertHistory(memberConversation, NEXT_PAGE, both, operatorRow, operatorRaw, operatorKey, Long.toString(OPERATOR_ID));
        assertHistory(guestConversation, FIRST_PAGE, guestHeaders, guestRow, guestRaw, guestKey,
            Long.toString(guestSession.id()), guest.token());

        var absent = error(read(Long.MAX_VALUE, FIRST_PAGE, member), status().isNotFound(), "SUPPORT_010");
        assertThat(error(read(memberConversation, FIRST_PAGE, bearer(MEMBER_ID + 2, MemberRole.CUSTOMER)),
            status().isNotFound(), "SUPPORT_010")).isEqualTo(absent);
        assertThat(error(read(memberConversation, FIRST_PAGE, guestHeaders), status().isNotFound(), "SUPPORT_010", guest.token())).isEqualTo(absent);
        assertThat(error(read(guestConversation, FIRST_PAGE, both), status().isNotFound(), "SUPPORT_010", guest.token())).isEqualTo(absent);
        var otherGuest = issueGuest();
        assertThat(error(read(guestConversation, FIRST_PAGE, guestHeaders(otherGuest.token())), status().isNotFound(), "SUPPORT_010",
            otherGuest.token())).isEqualTo(absent);

        String rejected = "rejected-synthetic@example.invalid";
        error(mvc.perform(get(CONVERSATIONS + "/{id}/messages", memberConversation).headers(member).param("cursor", rejected)),
            status().isBadRequest(), "SUPPORT_100", rejected);
        error(mvc.perform(post(CONVERSATIONS + "/{id}/messages", memberConversation).headers(member)
                .header("Idempotency-Key", memberKey).contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"" + rejected + "\"")),
            status().isBadRequest(), "SUPPORT_100", rejected, memberKey);
    }

    @Test
    void guestMessageCursorIsRejectedAtExpiryAndAfterCommittedRevocation() throws Exception {
        var expiring = issueGuest();
        var revocable = issueGuest();
        var expiringHeaders = guestHeaders(expiring.token());
        var revocableHeaders = guestHeaders(revocable.token());
        long expiringConversation = openTwoMessageConversation(expiringHeaders);
        long revocableConversation = openTwoMessageConversation(revocableHeaders);

        when(clock.instant()).thenReturn(expiring.expiresAt().minus(1, MICROS));
        read(expiringConversation, NEXT_PAGE, expiringHeaders).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.messages[0].content").value("second synthetic message"));
        read(revocableConversation, NEXT_PAGE, revocableHeaders).andExpect(status().isOk());
        guests.revoke(guests.resolve(revocable.token()).id());
        var revoked = error(read(revocableConversation, NEXT_PAGE, revocableHeaders),
            status().isUnauthorized(), "GUEST_SESSION_001", revocable.token(), "second synthetic message");
        read(expiringConversation, NEXT_PAGE, expiringHeaders).andExpect(status().isOk());

        when(clock.instant()).thenReturn(expiring.expiresAt());
        assertThat(error(read(expiringConversation, NEXT_PAGE, expiringHeaders),
            status().isUnauthorized(), "GUEST_SESSION_001", expiring.token(), "second synthetic message")).isEqualTo(revoked);
        assertThat(error(read(expiringConversation, NEXT_PAGE, new HttpHeaders()),
            status().isUnauthorized(), "GUEST_SESSION_001")).isEqualTo(revoked);
        assertThat(error(read(expiringConversation, NEXT_PAGE, guestHeaders("invalid-synthetic-token")),
            status().isUnauthorized(), "GUEST_SESSION_001", "invalid-synthetic-token")).isEqualTo(revoked);
    }

    private void assertDetail(long id, HttpHeaders credentials, String... hidden) throws Exception {
        var envelope = response(read(id, "", credentials).andExpect(status().isOk()));
        var data = envelope.path("dataBody");
        assertThat(data.propertyNames()).containsExactlyInAnyOrder("id", "locale", "channel", "status", "lastSeq");
        assertThat(data.path("id").isString()).isTrue();
        assertThat(data.path("id").asString()).isEqualTo(Long.toString(id));
        assertThat(envelope.toString()).doesNotContain(hidden);
    }

    private void assertHistory(long id, String suffix, HttpHeaders credentials, MessageEntity stored, String... hidden) throws Exception {
        var envelope = response(read(id, suffix, credentials).andExpect(status().isOk()));
        var page = envelope.path("dataBody");
        assertThat(page.propertyNames()).containsExactlyInAnyOrder("messages", "hasNext", "nextCursor", "lastSeq");
        assertThat(page.path("messages").size()).isOne();
        var message = page.path("messages").get(0);
        assertThat(message.propertyNames()).containsExactlyInAnyOrder("id", "conversationId", "seq", "authorType", "status", "content");
        assertThat(message.path("id").isString()).isTrue();
        assertThat(message.path("id").asString()).isEqualTo(Long.toString(stored.getId()));
        assertThat(message.path("conversationId").isString()).isTrue();
        assertThat(message.path("conversationId").asString()).isEqualTo(Long.toString(id));
        assertThat(message.path("authorType").asString()).isEqualTo(stored.getAuthorType().name());
        assertThat(message.path("content").asString()).isEqualTo(stored.getContent());
        assertThat(envelope.toString()).doesNotContain(hidden);
    }

    private long openTwoMessageConversation(HttpHeaders credentials) throws Exception {
        long id = openConversation(credentials);
        append(CONVERSATIONS, id, credentials, "00000000-0000-4000-8000-000000000472", "first synthetic message");
        append(CONVERSATIONS, id, credentials, "00000000-0000-4000-8000-000000000473", "second synthetic message");
        read(id, FIRST_PAGE, credentials).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.nextCursor").value(1)).andExpect(jsonPath("$.dataBody.hasNext").value(true));
        return id;
    }

    private long openConversation(HttpHeaders credentials) throws Exception {
        var data = response(mvc.perform(post(CONVERSATIONS).headers(credentials).contentType(MediaType.APPLICATION_JSON)
            .content("{\"locale\":\"KO\"}")).andExpect(status().isOk())).path("dataBody");
        return Long.parseLong(data.path("id").asString());
    }

    private void append(String path, long id, HttpHeaders credentials, String key, String content) throws Exception {
        mvc.perform(post(path + "/{id}/messages", id).headers(credentials).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json.createObjectNode().put("content", content).toString()))
            .andExpect(status().isOk());
    }

    private ResultActions read(long id, String suffix, HttpHeaders credentials) throws Exception {
        return mvc.perform(get(CONVERSATIONS + "/{id}" + suffix, id).headers(credentials))
            .andExpect(header().string("Cache-Control", "no-store"));
    }

    private GuestCredential issueGuest() throws Exception {
        var data = response(mvc.perform(post("/api/v1/support/guest-sessions")).andExpect(status().isCreated())).path("dataBody");
        return new GuestCredential(data.path("token").asString(), Instant.parse(data.path("expiresAt").asString()));
    }

    private record GuestCredential(String token, Instant expiresAt) {}

    private JsonNode response(ResultActions request) throws Exception {
        return json.readTree(request.andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsByteArray());
    }

    private JsonNode error(ResultActions request, ResultMatcher expectedStatus, String code, String... hidden) throws Exception {
        var error = response(request.andExpect(expectedStatus)
            .andExpect(jsonPath("$.dataHeader.resultCode").value(code)).andExpect(jsonPath("$.dataBody").doesNotExist()));
        if (hidden.length > 0) {
            assertThat(error.toString()).doesNotContain(hidden);
        }
        return error;
    }

    private static HttpHeaders bearer(long id, MemberRole role) {
        var credentials = new HttpHeaders();
        credentials.setBearerAuth(TestTokens.issuer(Instant.now()).issueAccessToken(id, role).tokenValue());
        return credentials;
    }

    private static HttpHeaders guestHeaders(String token) {
        var credentials = new HttpHeaders();
        credentials.set(GUEST_TOKEN, token);
        return credentials;
    }
}
