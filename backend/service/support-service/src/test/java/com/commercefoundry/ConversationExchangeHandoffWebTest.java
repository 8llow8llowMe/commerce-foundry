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

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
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
    "support.stream.relay.enabled=false", "commerce.messaging.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:exchange-handoff-web;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ConversationExchangeHandoffWebTest {

    private static final String CUSTOMER = "/api/v1/support/conversations/{id}";
    private static final String ADMIN = "/api/v1/admin/support/conversations";
    private static final long MANAGER_ID = TestTokens.MEMBER_ID + 3;
    private static final String EXCHANGE_GUIDANCE = "사이즈가 맞지 않으면 교환할 수 있나요?";
    private static final String KO_SIZE_ANSWER = "테스트용 사이즈 안내입니다.";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mvc;
    @Autowired private ConversationInternalUseCase conversations;
    @Autowired private KnowledgeProcessor knowledge;
    @Autowired private Clock clock;
    @MockitoBean private FaqDecisionPort faqDecision;
    @MockitoBean private SupportAiUsageClient ledger;
    @MockitoBean private SupportAiUsageMetricsClient metricsLedger;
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

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }
}
