package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import com.commercefoundry.domainlayer.conversation.application.service.processor.MessageContentPolicy;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.guestsession.application.port.in.GuestSessionInternalUseCase;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.global.messaging.OutboxRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * 비회원 이관이 꺼진 쇼핑몰(#471). 민감 정보가 있는 비회원 턴은 이관하지 않지만, 같은 질문의 게시 FAQ 가 있어도 AI 판정을 부르지 않고
 * 고정 안내로 떨어진다. 대화는 AI_ACTIVE 로 남고 이관 기록 · outbox 는 없다. 모든 값은 합성 시험 값이다.
 */
@SpringBootTest(classes = ConversationFaqFailureWebTest.FixtureApplication.class, properties = {
    "support.ai.enabled=true", "ai.enabled=false", "support.shipment-answer.enabled=false",
    "support.stream.relay.enabled=false", "commerce.messaging.enabled=false", "store.support.guest-handoff=false",
    "spring.datasource.url=jdbc:h2:mem:sensitive-guest-notice-web;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ConversationSensitiveGuestNoticeWebTest {

    private static final String CUSTOMER = "/api/v1/support/conversations/{id}";
    private static final String GUEST_TOKEN = "X-Support-Guest-Token";
    private static final long MANAGER_ID = 99L;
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

    @Test
    void guestCardNumberGetsTheFixedNoticeWithoutHandoffOrModel() throws Exception {
        String question = "카드번호 4111 1111 1111 1111 로 결제했어요";
        String title = STORED.canonicalizeAuthored(question);
        publishExactFaq(title);
        var guest = guests.issue();
        long conversationId = conversations.createForGuest(guest.token(), ConversationLocale.KO).id();

        String body = mvc.perform(post(CUSTOMER + "/messages", conversationId).header(GUEST_TOKEN, guest.token())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("content", question, "includeFaqAnswer", true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").isNotEmpty())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(body).doesNotContain("4111 1111 1111 1111");
        verifyNoInteractions(faqDecision, ledger, assignments);
        mvc.perform(get(CUSTOMER, conversationId).header(GUEST_TOKEN, guest.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.status").value("AI_ACTIVE"));
        assertThat(outbox.findAll()).noneMatch(row -> row.getAggregateId().equals(Long.toString(conversationId)));
    }

    private void publishExactFaq(String title) {
        Instant now = clock.instant();
        var draft = knowledge.create(KnowledgeType.FAQ, KnowledgeLocale.KO,
            new KnowledgeRevision.Content(title, "합성 안내입니다.", KnowledgeCategory.SIZE, now.minusSeconds(5), now.plusSeconds(3600)));
        knowledge.approve(draft.documentId(), 1, draft.version(), MANAGER_ID, now);
        knowledge.publish(draft.documentId(), 1, now);
        assertThat(knowledge.exactFaq(title, KnowledgeLocale.KO, clock.instant())).isPresent();
    }
}
