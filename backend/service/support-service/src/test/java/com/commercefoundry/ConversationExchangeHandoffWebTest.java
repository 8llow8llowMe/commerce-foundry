package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.event.ConversationHandoffRequestedMessage;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.guestsession.application.port.in.GuestSessionInternalUseCase;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes = ConversationFaqFailureWebTest.FixtureApplication.class, properties = {
    "support.ai.enabled=true", "ai.enabled=false", "support.shipment-answer.enabled=false",
    "support.stream.relay.enabled=false", "commerce.messaging.enabled=false", "store.support.guest-handoff=true",
    "spring.datasource.url=jdbc:h2:mem:exchange-handoff-web;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ConversationExchangeHandoffWebTest {

    private static final String CUSTOMER = "/api/v1/support/conversations/{id}";
    private static final String ADMIN = "/api/v1/admin/support/conversations";
    private static final String GUEST_TOKEN = "X-Support-Guest-Token";
    private static final long MANAGER_ID = TestTokens.MEMBER_ID + 3;
    private static final String EXCHANGE_GUIDANCE = "사이즈가 맞지 않으면 교환할 수 있나요?";
    private static final String KO_SIZE_ANSWER = "테스트용 사이즈 안내입니다.";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mvc;
    @Autowired private ConversationInternalUseCase conversations;
    @Autowired private KnowledgeProcessor knowledge;
    @Autowired private Clock clock;
    @Autowired private GuestSessionInternalUseCase guests;
    @Autowired private OutboxRepository outbox;
    @MockitoBean private FaqDecisionPort faqDecision;
    @MockitoBean private SupportAiUsageClient ledger;
    @MockitoBean private SupportAiUsageMetricsClient metricsLedger;
    @MockitoBean private SupportAiFailureMetricsClient failureLedger;
    @MockitoBean private SupportAssignmentEligibilityClient assignments;

    @BeforeEach
    void allowPublishedFaq() {
        when(faqDecision.permitsAnswer(anyLong(), anyLong(), anyString())).thenReturn(true);
    }

    @Test
    void exchangeGuidanceCanUseThePublishedFaqAndStaysOutsideTheWaitingQueue() throws Exception {
        long documentId = publishExactFaq(ConversationLocale.KO, EXCHANGE_GUIDANCE);
        long conversationId = conversations.createForMember(TestTokens.MEMBER_ID, ConversationLocale.KO).id();
        String customer = bearer(TestTokens.MEMBER_ID, MemberRole.CUSTOMER);

        var response = send(conversationId, customer, UUID.randomUUID().toString(), EXCHANGE_GUIDANCE)
            .andExpect(jsonPath("$.dataBody.authorType").value("CUSTOMER"))
            .andExpect(jsonPath("$.dataBody.faqAnswer.content").value(KO_SIZE_ANSWER))
            .andExpect(jsonPath("$.dataBody.faqAnswer.documentId").value(Long.toString(documentId)))
            .andExpect(jsonPath("$.dataBody.faqNotice").doesNotHaveJsonPath())
            .andReturn().getResponse();
        long sourceMessageId = Long.parseLong(JSON.readTree(response.getContentAsByteArray()).path("dataBody").path("id").asString());
        verify(faqDecision).permitsAnswer(conversationId, sourceMessageId, EXCHANGE_GUIDANCE);
        verifyNoMoreInteractions(faqDecision);

        mvc.perform(get(CUSTOMER, conversationId).header("Authorization", customer))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE"));
        mvc.perform(get(ADMIN).header("Authorization", bearer(MANAGER_ID, MemberRole.MANAGER)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.contents[?(@.id == '%s')]", conversationId).isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
        "KO, 1, " + EXCHANGE_GUIDANCE + " 이 상품을 교환해 주세요.",
        "EN, 2, How can I exchange a size that does not fit? I have a complaint about the support.",
        "KO, 4, 환불을 받을 수 있나요? 환불을 승인해 주세요.",
        "EN, 5, How can I get a refund? Please approve my refund."
    })
    void requestsRequiringHumanReviewEnterTheWaitingQueueWithoutAnAnswer(
        ConversationLocale locale, long memberOffset, String question
    ) throws Exception {
        publishExactFaq(locale, question);
        long memberId = TestTokens.MEMBER_ID + memberOffset;
        long conversationId = conversations.createForMember(memberId, locale).id();
        String customer = bearer(memberId, MemberRole.CUSTOMER);
        String manager = bearer(MANAGER_ID, MemberRole.MANAGER);
        String key = UUID.randomUUID().toString();

        var first = send(conversationId, customer, key, question)
            .andExpect(jsonPath("$.dataBody.authorType").value("CUSTOMER"))
            .andExpect(jsonPath("$.dataBody.seq").value(1))
            .andExpect(jsonPath("$.dataBody.content").value(question))
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").doesNotHaveJsonPath())
            .andReturn().getResponse().getContentAsByteArray();
        var replay = send(conversationId, customer, key, question).andReturn().getResponse().getContentAsByteArray();
        assertThat(JSON.readTree(replay).path("dataBody")).isEqualTo(JSON.readTree(first).path("dataBody"));
        verifyNoInteractions(faqDecision, ledger, assignments);

        mvc.perform(get(CUSTOMER, conversationId).header("Authorization", customer))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"));
        mvc.perform(get(CUSTOMER + "/messages", conversationId).header("Authorization", customer))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.lastSeq").value(1))
            .andExpect(jsonPath("$.dataBody.messages[*].content").value(contains(question)))
            .andExpect(jsonPath("$.dataBody.messages[*].authorType").value(contains("CUSTOMER")));

        String queuedConversation = "$.dataBody.contents[?(@.id == '%s')]".formatted(conversationId);
        mvc.perform(get(ADMIN).header("Authorization", manager))
            .andExpect(status().isOk())
            .andExpect(jsonPath(queuedConversation).value(hasSize(1)))
            .andExpect(jsonPath(queuedConversation + ".status.code").value(contains("WAITING_AGENT")))
            .andExpect(jsonPath(queuedConversation + ".handoffReason.code").value(contains("AI_DECISION")));
        mvc.perform(get(ADMIN + "/{id}", conversationId).header("Authorization", manager))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.conversation.id").value(Long.toString(conversationId)))
            .andExpect(jsonPath("$.dataBody.conversation.messageCount").value(1))
            .andExpect(jsonPath("$.dataBody.events").value(hasSize(1)))
            .andExpect(jsonPath("$.dataBody.events[0].kind.code").value("HANDOFF_REQUESTED"))
            .andExpect(jsonPath("$.dataBody.events[0].actorType.code").value("SYSTEM"))
            .andExpect(jsonPath("$.dataBody.events[0].reason.code").value("AI_DECISION"));
        assertSingleSystemHandoffNotice(conversationId, "AI_DECISION", question);
    }

    /** 비회원 상담원 연결이 켜진 쇼핑몰에서도 환불 승인 요청은 자동 답변 없이 대기열과 운영자 알림 대상에 한 번만 오른다. */
    @ParameterizedTest
    @CsvSource({
        "KO, 비회원인데 환불 받을 수 있을까요? 환불 승인 부탁드립니다.",
        "EN, Can a guest get a refund? Please approve the refund."
    })
    void guestRefundApprovalRequestsEnterTheWaitingQueueWithoutAnAnswer(ConversationLocale locale, String question) throws Exception {
        publishExactFaq(locale, question);
        var guest = guests.issue();
        long conversationId = conversations.createForGuest(guest.token(), locale).id();
        String manager = bearer(MANAGER_ID, MemberRole.MANAGER);
        String key = UUID.randomUUID().toString();

        var first = sendAsGuest(conversationId, guest.token(), key, question)
            .andExpect(jsonPath("$.dataBody.authorType").value("CUSTOMER"))
            .andExpect(jsonPath("$.dataBody.seq").value(1))
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").doesNotHaveJsonPath())
            .andReturn().getResponse().getContentAsByteArray();
        var replay = sendAsGuest(conversationId, guest.token(), key, question).andReturn().getResponse().getContentAsByteArray();
        assertThat(JSON.readTree(replay).path("dataBody")).isEqualTo(JSON.readTree(first).path("dataBody"));
        verifyNoInteractions(faqDecision, ledger, assignments);

        mvc.perform(get(CUSTOMER, conversationId).header(GUEST_TOKEN, guest.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"));
        mvc.perform(get(CUSTOMER + "/messages", conversationId).header(GUEST_TOKEN, guest.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.lastSeq").value(1))
            .andExpect(jsonPath("$.dataBody.messages[*].content").value(contains(question)))
            .andExpect(jsonPath("$.dataBody.messages[*].authorType").value(contains("CUSTOMER")));
        mvc.perform(get(ADMIN + "/{id}", conversationId).header("Authorization", manager))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.conversation.status.code").value("WAITING_AGENT"))
            .andExpect(jsonPath("$.dataBody.conversation.customerType.code").value("GUEST"))
            .andExpect(jsonPath("$.dataBody.conversation.handoffReason.code").value("AI_DECISION"))
            .andExpect(jsonPath("$.dataBody.events").value(hasSize(1)))
            .andExpect(jsonPath("$.dataBody.events[0].kind.code").value("HANDOFF_REQUESTED"))
            .andExpect(jsonPath("$.dataBody.events[0].actorType.code").value("SYSTEM"))
            .andExpect(jsonPath("$.dataBody.events[0].reason.code").value("AI_DECISION"));
        assertSingleSystemHandoffNotice(conversationId, "AI_DECISION", question, guest.token());
    }

    /** FAQ 판정 AI 장애(#471): 회원과(비회원 이관이 켜진 쇼핑몰의) 비회원 모두 안내 문구 없이 SYSTEM · AI_FAILURE 로 대기열에 한 번 오른다. */
    @ParameterizedTest
    @CsvSource({
        "true, KO, 6, 린넨 원단은 세탁하면 줄어드나요?",
        "false, EN, 0, Does brushed cotton shrink after washing?"
    })
    void faqDecisionFailureEntersTheWaitingQueueAsAiFailure(boolean member, ConversationLocale locale, long memberOffset, String question)
        throws Exception {
        publishExactFaq(locale, question);
        when(faqDecision.permitsAnswer(anyLong(), anyLong(), anyString()))
            .thenThrow(new AiException(AiException.Reason.UNAVAILABLE, "synthetic-private-upstream-detail"));
        long memberId = TestTokens.MEMBER_ID + memberOffset;
        var guest = member ? null : guests.issue();
        long conversationId = member ? conversations.createForMember(memberId, locale).id() : conversations.createForGuest(guest.token(), locale).id();
        String key = UUID.randomUUID().toString();

        var sent = member ? send(conversationId, bearer(memberId, MemberRole.CUSTOMER), key, question)
            : sendAsGuest(conversationId, guest.token(), key, question);
        String body = sent.andExpect(jsonPath("$.dataBody.authorType").value("CUSTOMER"))
            .andExpect(jsonPath("$.dataBody.seq").value(1))
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").doesNotHaveJsonPath())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("synthetic-private-upstream-detail", "UNAVAILABLE");
        verify(faqDecision).permitsAnswer(anyLong(), anyLong(), anyString());
        verifyNoMoreInteractions(faqDecision);

        mvc.perform(get(ADMIN + "/{id}", conversationId).header("Authorization", bearer(MANAGER_ID, MemberRole.MANAGER)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.conversation.status.code").value("WAITING_AGENT"))
            .andExpect(jsonPath("$.dataBody.conversation.customerType.code").value(member ? "CUSTOMER" : "GUEST"))
            .andExpect(jsonPath("$.dataBody.conversation.handoffReason.code").value("AI_FAILURE"))
            .andExpect(jsonPath("$.dataBody.events").value(hasSize(1)))
            .andExpect(jsonPath("$.dataBody.events[0].kind.code").value("HANDOFF_REQUESTED"))
            .andExpect(jsonPath("$.dataBody.events[0].actorType.code").value("SYSTEM"))
            .andExpect(jsonPath("$.dataBody.events[0].reason.code").value("AI_FAILURE"));
        if (member) {
            assertSingleSystemHandoffNotice(conversationId, "AI_FAILURE", question);
        } else {
            assertSingleSystemHandoffNotice(conversationId, "AI_FAILURE", question, guest.token());
        }
    }

    /** 운영자 알림(CS_HANDOFF)의 원천인 이관 이벤트는 한 건이고, 고객 문구 · 비회원 토큰을 싣지 않는다. */
    private void assertSingleSystemHandoffNotice(long conversationId, String reason, String... excluded) {
        var rows = outbox.findAll().stream().filter(row -> row.getAggregateId().equals(Long.toString(conversationId))).toList();
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getEventType()).isEqualTo(ConversationHandoffRequestedMessage.EVENT_TYPE);
            var payload = JSON.readTree(row.getPayload()).path("payload");
            assertThat(payload.path("conversationId").asString()).isEqualTo(Long.toString(conversationId));
            assertThat(payload.path("reason").asString()).isEqualTo(reason);
            assertThat(payload.path("requestedBy").asString()).isEqualTo("SYSTEM");
            assertThat(row.getPayload()).doesNotContain(excluded);
        });
    }

    private long publishExactFaq(ConversationLocale locale, String title) {
        Instant now = clock.instant();
        var knowledgeLocale = KnowledgeLocale.valueOf(locale.name());
        String answer = locale == ConversationLocale.KO ? KO_SIZE_ANSWER : "Synthetic size guide.";
        // EXCHANGE_REFUND는 자동 답변 후보 범위 밖이다. 합성 SIZE 문서로 정확히 일치하는 후보가 있어도 이관이 우선하는지 검증한다.
        var draft = knowledge.create(KnowledgeType.FAQ, knowledgeLocale,
            new KnowledgeRevision.Content(title, answer, KnowledgeCategory.SIZE, now.minusSeconds(5), now.plusSeconds(3600)));
        knowledge.approve(draft.documentId(), 1, draft.version(), MANAGER_ID, now);
        knowledge.publish(draft.documentId(), 1, now);
        assertThat(knowledge.exactFaq(title, knowledgeLocale, clock.instant()).orElseThrow().documentId()).isEqualTo(draft.documentId());
        return draft.documentId();
    }

    private ResultActions send(long conversationId, String customer, String key, String question) throws Exception {
        return mvc.perform(post(CUSTOMER + "/messages", conversationId).header("Authorization", customer).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of("content", question, "includeFaqAnswer", true))))
            .andExpect(status().isOk());
    }

    private ResultActions sendAsGuest(long conversationId, String guestToken, String key, String question) throws Exception {
        return mvc.perform(post(CUSTOMER + "/messages", conversationId).header(GUEST_TOKEN, guestToken).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of("content", question, "includeFaqAnswer", true))))
            .andExpect(status().isOk());
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }
}
