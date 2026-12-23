package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.event.ConversationHandoffRequestedMessage;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import com.commercefoundry.domainlayer.conversation.application.service.processor.MessageContentPolicy;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReasonDetail;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * 민감 정보 · 금전 약속 이관(#471). 같은 질문의 게시 FAQ 가 있어도 AI 판정을 부르지 않고 SYSTEM · AI_DECISION 으로 대기열에 한 번 오른다.
 * 이관 기록 · 알림 이벤트에는 진입 경로 코드만 있고 고객 문구 · 민감 값은 없다. 모든 값은 합성 테스트 값이다.
 */
@SpringBootTest(classes = ConversationFaqFailureWebTest.FixtureApplication.class, properties = {
    "support.ai.enabled=true", "ai.enabled=false", "support.shipment-answer.enabled=false",
    "support.stream.relay.enabled=false", "commerce.messaging.enabled=false", "store.support.guest-handoff=true",
    "spring.datasource.url=jdbc:h2:mem:sensitive-handoff-web;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ConversationSensitiveHandoffWebTest {

    private static final String CUSTOMER = "/api/v1/support/conversations/{id}";
    private static final String ADMIN = "/api/v1/admin/support/conversations";
    private static final String GUEST_TOKEN = "X-Support-Guest-Token";
    private static final long MANAGER_ID = TestTokens.MEMBER_ID + 3;
    private static final MessageContentPolicy STORED = new MessageContentPolicy();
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

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "KO | 11 | 본인 확인용 주민번호 900101-1234567 입니다 | 900101-1234567 | SENSITIVE_INFO",
        "KO | 12 | 결제 카드 4111-1111-1111-1111 로 다시 결제해 주세요 | 4111-1111-1111-1111 | SENSITIVE_INFO",
        "KO | 13 | 입금 계좌는 110-123-456789 입니다 | 110-123-456789 | SENSITIVE_INFO",
        "KO | 14 | 로그인 비밀번호는 qwer1234 입니다 | qwer1234 | SENSITIVE_INFO",
        "EN | 15 | My card number is 4012888888881881 | 4012888888881881 | SENSITIVE_INFO",
        "EN | 16 | The OTP is 482913 | 482913 | SENSITIVE_INFO",
        "KO | 17 | 불량 상품 때문에 3만원 돌려주세요 | 3만원 | MONETARY",
        "EN | 18 | I will take you to court over this | court | MONETARY"
    })
    void sensitiveOrMonetaryMessagesEnterTheWaitingQueueWithoutCallingTheModel(
        ConversationLocale locale, long memberOffset, String question, String excluded, HandoffReasonDetail detail
    ) throws Exception {
        publishExactFaq(locale, stored(question));
        long memberId = TestTokens.MEMBER_ID + memberOffset;
        long conversationId = conversations.createForMember(memberId, locale).id();
        String customer = bearer(memberId, MemberRole.CUSTOMER);

        send(post(CUSTOMER + "/messages", conversationId).header("Authorization", customer), question)
            .andExpect(jsonPath("$.dataBody.authorType").value("CUSTOMER"))
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").doesNotHaveJsonPath());
        verifyNoInteractions(faqDecision, ledger, assignments);

        mvc.perform(get(CUSTOMER, conversationId).header("Authorization", customer))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.status").value("WAITING_AGENT"))
            .andExpect(jsonPath("$..reasonDetail").isEmpty());
        assertSystemDecisionHandoff(detail, conversationId, question, excluded);
    }

    @Test
    void spacedAccountNumberHandsOffFromRawInputWithoutCallingTheModel() throws Exception {
        // 기존 저장 마스킹은 이 합성 값을 가리지만 카드 검증(Luhn)은 통과하지 않는다.
        String account = "4321 7643 23456";
        String question = "Account number " + account;
        String maskedQuestion = "Account number [CARD]";
        publishExactFaq(ConversationLocale.EN, maskedQuestion);
        long memberId = TestTokens.MEMBER_ID + 21;
        long conversationId = conversations.createForMember(memberId, ConversationLocale.EN).id();
        String customer = bearer(memberId, MemberRole.CUSTOMER);

        String body = send(post(CUSTOMER + "/messages", conversationId).header("Authorization", customer), question)
            .andExpect(jsonPath("$.dataBody.content").value(maskedQuestion))
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").doesNotHaveJsonPath())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(account);
        verifyNoInteractions(faqDecision, ledger, metricsLedger, failureLedger, assignments);
        assertSystemDecisionHandoff(HandoffReasonDetail.SENSITIVE_INFO, conversationId, question, account);
    }

    /** 비밀번호 · 인증번호 값은 응답 · 고객 이력 · 상담원 화면 어디에도 남지 않는다(#1783). */
    @Test
    void credentialValueIsHiddenFromEveryMessageRead() throws Exception {
        long memberId = TestTokens.MEMBER_ID + 22;
        long conversationId = conversations.createForMember(memberId, ConversationLocale.KO).id();
        String customer = bearer(memberId, MemberRole.CUSTOMER);

        send(post(CUSTOMER + "/messages", conversationId).header("Authorization", customer), "인증번호 482 913 이 안 맞아요")
            .andExpect(jsonPath("$.dataBody.content").value("인증번호 [SECRET] 이 안 맞아요"));
        mvc.perform(get(CUSTOMER + "/messages", conversationId).header("Authorization", customer))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.messages[0].content").value("인증번호 [SECRET] 이 안 맞아요"));
        mvc.perform(get(ADMIN + "/{id}/messages", conversationId).header("Authorization", bearer(MANAGER_ID, MemberRole.MANAGER)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.messages[0].content").value("인증번호 [SECRET] 이 안 맞아요"));
        assertSystemDecisionHandoff(HandoffReasonDetail.SENSITIVE_INFO, conversationId, "482 913");
    }

    @Test
    void guestCardNumberEntersTheWaitingQueueWithoutCallingTheModel() throws Exception {
        String question = "카드번호 4111 1111 1111 1111 로 결제했어요";
        publishExactFaq(ConversationLocale.KO, stored(question));
        var guest = guests.issue();
        long conversationId = conversations.createForGuest(guest.token(), ConversationLocale.KO).id();

        String body = send(post(CUSTOMER + "/messages", conversationId).header(GUEST_TOKEN, guest.token()), question)
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("4111 1111 1111 1111");
        verifyNoInteractions(faqDecision, ledger, assignments);
        assertSystemDecisionHandoff(HandoffReasonDetail.SENSITIVE_INFO, conversationId, question, "4111 1111 1111 1111", guest.token());
    }

    /** 같은 멱등 키로 다시 보내면 같은 메시지를 재생할 뿐 이관 · 이관 기록 · outbox 는 한 번이다 — 재생은 원문 민감 판정을 다시 쓰지 않는다. */
    @Test
    void replayingTheSameKeyHandsOffOnlyOnce() throws Exception {
        String question = "결제한 카드는 5555 5555 5555 4444 입니다";
        publishExactFaq(ConversationLocale.KO, stored(question));
        long memberId = TestTokens.MEMBER_ID + 20;
        long conversationId = conversations.createForMember(memberId, ConversationLocale.KO).id();
        String customer = bearer(memberId, MemberRole.CUSTOMER);
        String key = UUID.randomUUID().toString();

        String first = send(post(CUSTOMER + "/messages", conversationId).header("Authorization", customer), question, key)
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String replay = send(post(CUSTOMER + "/messages", conversationId).header("Authorization", customer), question, key)
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").doesNotHaveJsonPath())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(JSON.readTree(replay).path("dataBody").path("id").asString()).isNotBlank()
            .isEqualTo(JSON.readTree(first).path("dataBody").path("id").asString());
        verifyNoInteractions(faqDecision, ledger, assignments);
        assertSystemDecisionHandoff(HandoffReasonDetail.SENSITIVE_INFO, conversationId, question, "5555 5555 5555 4444");
    }

    /** 주문번호 · 휴대폰 번호만 있는 문의는 이관하지 않는다 — 게시 FAQ 판정을 그대로 거친다. */
    @Test
    void orderAndPhoneNumbersAloneStayWithTheAutomaticAnswer() throws Exception {
        String question = "주문번호 4611686018427387904 배송 문의, 연락처 010-1234-5678";
        publishExactFaq(ConversationLocale.KO, stored(question));
        long memberId = TestTokens.MEMBER_ID + 19;
        long conversationId = conversations.createForMember(memberId, ConversationLocale.KO).id();
        String customer = bearer(memberId, MemberRole.CUSTOMER);

        send(post(CUSTOMER + "/messages", conversationId).header("Authorization", customer), question)
            .andExpect(jsonPath("$.dataBody.faqAnswer.content").exists());
        verify(faqDecision).permitsAnswer(anyLong(), anyLong(), anyString());
        mvc.perform(get(CUSTOMER, conversationId).header("Authorization", customer))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE"));
        assertThat(outbox.findAll()).noneMatch(row -> row.getAggregateId().equals(Long.toString(conversationId)));
    }

    /** 고객이 직접 요청한 이관에는 세부 사유가 없다(#1783). */
    @Test
    void customerRequestedHandoffHasNoReasonDetail() throws Exception {
        long memberId = TestTokens.MEMBER_ID + 23;
        long conversationId = conversations.createForMember(memberId, ConversationLocale.KO).id();

        mvc.perform(post(CUSTOMER + "/handoff", conversationId).header("Authorization", bearer(memberId, MemberRole.CUSTOMER)))
            .andExpect(status().isOk());

        mvc.perform(get(ADMIN + "/{id}", conversationId).header("Authorization", bearer(MANAGER_ID, MemberRole.MANAGER)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.events").value(hasSize(1)))
            .andExpect(jsonPath("$.dataBody.events[0].reason.code").value("CUSTOMER_REQUEST"))
            .andExpect(jsonPath("$.dataBody.events[0].reasonDetail").isEmpty());
    }

    /** 대기열 · 이관 기록은 SYSTEM · AI_DECISION 하나이고, 운영자 알림 이벤트에는 고객 문구 · 민감 값이 없다. */
    private void assertSystemDecisionHandoff(HandoffReasonDetail detail, long conversationId, String... excluded) throws Exception {
        mvc.perform(get(ADMIN + "/{id}", conversationId).header("Authorization", bearer(MANAGER_ID, MemberRole.MANAGER)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.conversation.status.code").value("WAITING_AGENT"))
            .andExpect(jsonPath("$.dataBody.conversation.handoffReason.code").value("AI_DECISION"))
            .andExpect(jsonPath("$.dataBody.events").value(hasSize(1)))
            .andExpect(jsonPath("$.dataBody.events[0].kind.code").value("HANDOFF_REQUESTED"))
            .andExpect(jsonPath("$.dataBody.events[0].actorType.code").value("SYSTEM"))
            .andExpect(jsonPath("$.dataBody.events[0].reason.code").value("AI_DECISION"))
            .andExpect(jsonPath("$.dataBody.events[0].reasonDetail.code").value(detail.name()))
            .andExpect(jsonPath("$.dataBody.events[0].reasonDetail.name").value(detail.getDisplayName()));
        var rows = outbox.findAll().stream().filter(row -> row.getAggregateId().equals(Long.toString(conversationId))).toList();
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getEventType()).isEqualTo(ConversationHandoffRequestedMessage.EVENT_TYPE);
            var payload = JSON.readTree(row.getPayload()).path("payload");
            assertThat(payload.propertyNames()).containsExactlyInAnyOrder("conversationId", "handoffId", "reason", "requestedBy", "requestedAt");
            assertThat(payload.path("reason").asString()).isEqualTo("AI_DECISION");
            assertThat(payload.path("requestedBy").asString()).isEqualTo("SYSTEM");
            assertThat(row.getPayload()).doesNotContain(excluded);
        });
    }

    /** 고객 메시지는 마스킹해 저장되고 FAQ 는 저장 본문과 맞춘다 — 분류가 없었다면 모델 판정까지 갔을 질문이다. */
    private static String stored(String question) {
        return STORED.canonicalizeAuthored(question);
    }

    private void publishExactFaq(ConversationLocale locale, String title) {
        Instant now = clock.instant();
        var knowledgeLocale = KnowledgeLocale.valueOf(locale.name());
        var draft = knowledge.create(KnowledgeType.FAQ, knowledgeLocale,
            new KnowledgeRevision.Content(title, "합성 안내입니다.", KnowledgeCategory.SIZE, now.minusSeconds(5), now.plusSeconds(3600)));
        knowledge.approve(draft.documentId(), 1, draft.version(), MANAGER_ID, now);
        knowledge.publish(draft.documentId(), 1, now);
        assertThat(knowledge.exactFaq(title, knowledgeLocale, clock.instant())).isPresent();
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String question) throws Exception {
        return send(request, question, UUID.randomUUID().toString());
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String question, String key) throws Exception {
        return mvc.perform(request.header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("content", question, "includeFaqAnswer", true))))
            .andExpect(status().isOk());
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }
}
