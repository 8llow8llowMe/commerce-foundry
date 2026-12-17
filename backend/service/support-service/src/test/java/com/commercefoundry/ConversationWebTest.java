package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.domainlayer.guestsession.application.port.in.GuestSessionInternalUseCase;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties =
    "spring.datasource.url=jdbc:h2:mem:conversation-web;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support"
)
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ConversationWebTest {
    @Autowired MockMvc mvc;
    @Autowired ConversationInternalUseCase conversations;
    @Autowired GuestSessionInternalUseCase guests;
    @Autowired MessageRepository messageRepository;
    @Autowired ConversationEventRepository eventRepository;
    @Autowired ConversationRepository conversationRepository;
    @MockitoBean ConversationStreamTicketPort streamTickets;

    /** 회원당 열린 대화는 하나라(#470 B2b-2) 시험마다 같은 회원으로 새로 시작한다. */
    @BeforeEach
    void clean() {
        messageRepository.deleteAllInBatch();
        eventRepository.deleteAllInBatch();
        conversationRepository.deleteAllInBatch();
    }

    @Test
    void openReturnsTheSameOpenConversationForMemberAndGuestAndRequiresLocale() throws Exception {
        String auth = bearer(TestTokens.MEMBER_ID, MemberRole.CUSTOMER);
        String first = mvc.perform(post(OPEN).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE")).andExpect(jsonPath("$.dataBody.locale").value("KO"))
            .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(first, "$.dataBody.id");
        mvc.perform(post(OPEN).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"EN\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.id").value(id)).andExpect(jsonPath("$.dataBody.locale").value("KO"));

        var guest = guests.issue();
        String guestId = JsonPath.read(mvc.perform(post(OPEN).header("X-Support-Guest-Token", guest.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"EN\"}")).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(), "$.dataBody.id");
        assertThat(guestId).isNotEqualTo(id);
        mvc.perform(post(OPEN).header("X-Support-Guest-Token", guest.token()).contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.id").value(guestId));
        assertThat(conversationRepository.count()).isEqualTo(2);

        mvc.perform(post(OPEN).header("Authorization", bearer(TestTokens.MEMBER_ID + 1, MemberRole.CUSTOMER))
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_111"));
        mvc.perform(post(OPEN).contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"KO\"}"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.dataHeader.resultCode").value("GUEST_SESSION_001"));
        for (MemberRole role : MemberRole.OPERATOR_ROLES) {
            mvc.perform(post(OPEN).header("Authorization", bearer(TestTokens.MEMBER_ID, role)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"locale\":\"KO\"}")).andExpect(status().isForbidden());
        }
        assertThat(conversationRepository.count()).isEqualTo(2);
    }

    @Test
    void customerBearerWinsAndInvalidBearerNeverFallsBack() throws Exception {
        var guest = guests.issue();
        long own = conversations.createForMember(TestTokens.MEMBER_ID, ConversationLocale.KO).id();
        long guestConversation = conversations.createForGuest(guest.token(), ConversationLocale.KO).id();
        mvc.perform(get(path(own)).header("Authorization", bearer(TestTokens.MEMBER_ID, MemberRole.CUSTOMER))
                .header("X-Support-Guest-Token", "invalid"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataBody.id").value(String.valueOf(own)));
        mvc.perform(get(path(guestConversation)).header("Authorization", bearer(TestTokens.MEMBER_ID, MemberRole.CUSTOMER))
                .header("X-Support-Guest-Token", guest.token()))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"));
        for (String token : new String[]{"Bearer broken", "Bearer " + TestTokens.issuer(Instant.now().minusSeconds(7200))
            .issueAccessToken(TestTokens.MEMBER_ID, MemberRole.CUSTOMER).tokenValue()}) {
            mvc.perform(get(path(guestConversation)).header("Authorization", token).header("X-Support-Guest-Token", guest.token()))
                .andExpect(status().isUnauthorized()).andExpect(header().string("Cache-Control", "no-store"));
        }
        for (MemberRole role : MemberRole.OPERATOR_ROLES) {
            mvc.perform(get(path(guestConversation)).header("Authorization", bearer(TestTokens.MEMBER_ID, role))
                    .header("X-Support-Guest-Token", guest.token())).andExpect(status().isForbidden());
        }
    }

    @Test
    void guestAuthorizationAndOwnershipAreRequiredForEveryOperation() throws Exception {
        var guest = guests.issue();
        long id = conversations.createForGuest(guest.token(), ConversationLocale.EN).id();
        mvc.perform(get(path(id))).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.dataHeader.resultCode").value("GUEST_SESSION_001"));
        mvc.perform(get(path(id)).header("X-Support-Guest-Token", "invalid")).andExpect(status().isUnauthorized());
        String otherGuest = guests.issue().token();
        mvc.perform(get(path(id)).header("X-Support-Guest-Token", otherGuest)).andExpect(status().isNotFound());
        mvc.perform(get(path(id) + "/messages?cursor=-1&size=0").header("X-Support-Guest-Token", otherGuest))
            .andExpect(status().isNotFound());
        mvc.perform(post(path(id) + "/messages").header("X-Support-Guest-Token", otherGuest)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hello\"}"))
            .andExpect(status().isNotFound());
        mvc.perform(get(path(id)).header("X-Support-Guest-Token", guest.token())).andExpect(status().isOk());
        guests.revoke(guest.id());
        mvc.perform(get(path(id)).header("X-Support-Guest-Token", guest.token())).andExpect(status().isUnauthorized());
    }

    @Test
    void appendReplayAndCursorUseTheExistingPersistenceContract() throws Exception {
        long id = conversations.createForMember(TestTokens.MEMBER_ID, ConversationLocale.KO).id();
        String auth = bearer(TestTokens.MEMBER_ID, MemberRole.CUSTOMER);
        String key = UUID.randomUUID().toString();
        String response = mvc.perform(post(path(id) + "/messages").header("Authorization", auth).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hello 010-1234-5678\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.seq").value(1))
            .andExpect(jsonPath("$.dataBody.content").value("hello [PHONE]"))
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotExist()).andExpect(jsonPath("$.dataBody.faqNotice").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        String replay = mvc.perform(post(path(id) + "/messages").header("Authorization", auth).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hello 010-1234-5678\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(replay).isEqualTo(response);
        mvc.perform(post(path(id) + "/messages").header("Authorization", auth).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hello 010-1234-5678\",\"includeFaqAnswer\":true}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.faqAnswer").doesNotExist())
            .andExpect(jsonPath("$.dataBody.faqNotice").doesNotExist());
        mvc.perform(post(path(id) + "/messages").header("Authorization", auth).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"second\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.seq").value(2));
        mvc.perform(get(path(id) + "/messages").header("Authorization", auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.messages.length()").value(2))
            .andExpect(jsonPath("$.dataBody.nextCursor").value(2)).andExpect(jsonPath("$.dataBody.hasNext").value(false));
        mvc.perform(get(path(id) + "/messages?size=1").header("Authorization", auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.nextCursor").value(1)).andExpect(jsonPath("$.dataBody.hasNext").value(true));
        mvc.perform(get(path(id) + "/messages?cursor=1&size=1").header("Authorization", auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.messages[0].seq").value(2));
        mvc.perform(get(path(id) + "/messages?cursor=3").header("Authorization", auth)).andExpect(status().isBadRequest());
        mvc.perform(get(path(id) + "/messages?size=101").header("Authorization", auth)).andExpect(status().isBadRequest());
        mvc.perform(post(path(id) + "/messages").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hello\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_112"));
        String other = bearer(TestTokens.MEMBER_ID + 1, MemberRole.CUSTOMER);
        mvc.perform(get(path(id)).header("Authorization", other)).andExpect(status().isNotFound());
        mvc.perform(get(path(id) + "/messages?cursor=-1").header("Authorization", other))
            .andExpect(status().isNotFound()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"))
            .andExpect(jsonPath("$.dataBody").doesNotExist());
        mvc.perform(post(path(id) + "/messages").header("Authorization", other)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"other member\"}"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"));
        mvc.perform(get(path(1)).header("Authorization", auth)).andExpect(status().isNotFound());
    }

    @Test
    void guestAppendReplayCursorAndContentErrorsUseTheSameWebContract() throws Exception {
        var guest = guests.issue();
        long id = conversations.createForGuest(guest.token(), ConversationLocale.KO).id();
        String key = UUID.randomUUID().toString();
        String first = mvc.perform(post(path(id) + "/messages").header("X-Support-Guest-Token", guest.token())
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"guest message\"}"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andReturn().getResponse().getContentAsString();
        String replay = mvc.perform(post(path(id) + "/messages").header("X-Support-Guest-Token", guest.token())
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"guest message\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(replay).isEqualTo(first);
        mvc.perform(get(path(id) + "/messages?cursor=1").header("X-Support-Guest-Token", guest.token()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.messages.length()").value(0))
            .andExpect(jsonPath("$.dataBody.nextCursor").value(1));
        mvc.perform(post(path(id) + "/messages").header("X-Support-Guest-Token", guest.token())
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"different\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_014"));
        for (String content : new String[]{"", "x".repeat(2001), "\u0000"}) {
            mvc.perform(post(path(id) + "/messages").header("X-Support-Guest-Token", guest.token())
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"content\":\"" + content.replace("\u0000", "\\u0000") + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_113"));
        }
        mvc.perform(post(path(id) + "/messages").header("X-Support-Guest-Token", guest.token())
                .header("Idempotency-Key", key.toUpperCase(java.util.Locale.ROOT))
                .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"guest message\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_112"));
    }

    @Test
    void handoffAndCancelAreIdempotentOwnerOnlyAndGuestEntryFollowsTheFlag() throws Exception {
        long id = conversations.createForMember(TestTokens.MEMBER_ID, ConversationLocale.KO).id();
        String auth = bearer(TestTokens.MEMBER_ID, MemberRole.CUSTOMER);
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(path(id) + "/handoff").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.dataBody.id").value(String.valueOf(id))).andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"))
                // 상담 영업시간은 기본 꺼짐(#471) — 상담원 대기여도 안내 키가 없는 기존 모양이다
                .andExpect(jsonPath("$.dataBody.handoffNotice").doesNotHaveJsonPath());
        }
        mvc.perform(get(path(id)).header("Authorization", auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"))
            .andExpect(jsonPath("$.dataBody.handoffNotice").doesNotHaveJsonPath());
        String other = bearer(TestTokens.MEMBER_ID + 1, MemberRole.CUSTOMER);
        mvc.perform(post(path(id) + "/handoff").header("Authorization", other))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"));
        mvc.perform(post(path(id) + "/handoff/cancel").header("Authorization", other)).andExpect(status().isNotFound());
        for (MemberRole role : MemberRole.OPERATOR_ROLES) {
            mvc.perform(post(path(id) + "/handoff").header("Authorization", bearer(TestTokens.MEMBER_ID, role))).andExpect(status().isForbidden());
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(path(id) + "/handoff/cancel").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE"));
        }

        // 기본 설정은 비회원 상담원 연결이 꺼져 있다 (store.support.guest-handoff)
        var guest = guests.issue();
        long guestConversation = conversations.createForGuest(guest.token(), ConversationLocale.KO).id();
        mvc.perform(post(path(guestConversation) + "/handoff")).andExpect(status().isUnauthorized());
        mvc.perform(post(path(guestConversation) + "/handoff").header("X-Support-Guest-Token", guests.issue().token()))
            .andExpect(status().isNotFound());
        mvc.perform(post(path(guestConversation) + "/handoff").header("X-Support-Guest-Token", guest.token()))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_022"));
        mvc.perform(post(path(guestConversation) + "/handoff/cancel").header("X-Support-Guest-Token", guest.token()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE"));
    }

    @Test
    void streamTicketIsIssuedOnlyForTheMembersOwnConversation() throws Exception {
        long memberId = TestTokens.MEMBER_ID;
        long id = conversations.createForMember(memberId, ConversationLocale.KO).id();
        String owner = bearer(memberId, MemberRole.CUSTOMER);
        String other = bearer(memberId + 1, MemberRole.CUSTOMER);

        mvc.perform(post(path(id) + "/stream-tickets").header("Authorization", other))
            .andExpect(status().isNotFound()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"))
            .andExpect(jsonPath("$.dataBody").doesNotExist());
        mvc.perform(post(path(1) + "/stream-tickets").header("Authorization", owner))
            .andExpect(status().isNotFound()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataHeader.resultCode").value("SUPPORT_010"))
            .andExpect(jsonPath("$.dataBody").doesNotExist());
        verifyNoInteractions(streamTickets);

        String response = mvc.perform(post(path(id) + "/stream-tickets").header("Authorization", owner))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataBody.path").value("/ws/v1/support"))
            .andExpect(jsonPath("$.dataBody.expiresInSeconds").value(60))
            .andReturn().getResponse().getContentAsString();
        String ticket = JsonPath.read(response, "$.dataBody.ticket");
        assertThat(ticket).hasSize(43);
        verify(streamTickets).save(ticket, ConversationStreamGrant.member(id, memberId), Duration.ofSeconds(60));
    }

    private static final String OPEN = "/api/v1/support/conversations";

    private static String path(long id) { return "/api/v1/support/conversations/" + id; }
    private static String bearer(long id, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(id, role).tokenValue();
    }
}
