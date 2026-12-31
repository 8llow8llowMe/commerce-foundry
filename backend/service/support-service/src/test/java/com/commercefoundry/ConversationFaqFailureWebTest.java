package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient.ReserveRequest;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient.SettleRequest;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportOwnedOrderClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportOwnedShipmentClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationCatalogAnswerTurnFacade;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import feign.Request;
import feign.Response;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes = ConversationFaqFailureWebTest.FixtureApplication.class, properties = {
    "support.ai.enabled=true", "support.stream.relay.enabled=false", "ai.enabled=true", "ai.provider=openai", "ai.features.support-faq.provider=openai",
    "ai.features.support-catalog.provider=openai",
    "support.shipment-answer.enabled=true",
    // 판정 장애 이관(#471)을 끈 동작 — 고정 안내만 주고 대화는 AI_ACTIVE 로 둔다. 켠 동작은 ConversationExchangeHandoffWebTest · MessagePersistenceContract
    "support.faq-answer.decision-failure-handoff=false",
    "ai.read-timeout=4s", "ai.request-timeout=5s", "ai.allow-insecure-loopback=true", "ai.openai.api-key=stub-openai-key", "ai.openai.model=synthetic-model",
    "spring.datasource.url=jdbc:h2:mem:faq-failure-web;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Execution(ExecutionMode.SAME_THREAD)
class ConversationFaqFailureWebTest {

    private static final String MESSAGES = "/api/v1/support/conversations/{id}/messages";
    private static final long CALL_ID = 42L;
    private static final String UPSTREAM_DETAIL = "synthetic-private-upstream-detail";
    private static final String PRIOR_MESSAGE = "Synthetic earlier conversation content.";
    private static final String KO_NOTICE = "자동 답변을 확인하지 못했습니다. 상담 안내를 확인해 주세요.";
    private static final String EN_NOTICE = "We could not verify an automatic answer. Please check the support guidance.";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger PROVIDER_POSTS = new AtomicInteger();
    private static final ExecutorService PROVIDER_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static volatile CountDownLatch releaseResponse;
    private static volatile String providerRequest;
    private static volatile String providerResponse;
    private static final HttpServer PROVIDER = startProvider();

    @Autowired MockMvc mvc;
    @Autowired Clock clock;
    @Autowired ConversationInternalUseCase conversations;
    @Autowired ConversationMessageInternalUseCase conversationMessages;
    @Autowired ConversationRepository conversationRepository;
    @Autowired MessageRepository messages;
    @Autowired KnowledgeProcessor knowledge;
    @Autowired ObjectProvider<ConversationCatalogAnswerTurnFacade> catalogTurns;
    @MockitoBean PublicCatalogEvidencePort catalog;
    @MockitoBean SupportAiUsageClient ledger;
    @MockitoBean SupportAiUsageMetricsClient metricsLedger;
    @MockitoBean SupportAiFailureMetricsClient failureLedger;
    @MockitoBean SupportAssignmentEligibilityClient assignments;
    @MockitoBean SupportOwnedOrderClient orders;
    @MockitoBean SupportOwnedShipmentClient shipments;

    /** 외부 서비스의 Feign 등록은 제외하고 각 클라이언트를 합성 응답으로 대체한다. */
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @ComponentScan(basePackages = {"com.commercefoundry.domainlayer", "com.commercefoundry.global"},
        excludeFilters = {
            @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = TestComponent.class),
            @ComponentScan.Filter(type = FilterType.REGEX,
                pattern = "com\\.commercefoundry\\.global\\.config\\.Support(?:Service|AiUsage)FeignConfig(?:\\$.*)?")
        })
    static class FixtureApplication {
    }

    @DynamicPropertySource
    static void providerAddress(DynamicPropertyRegistry registry) {
        registry.add("ai.openai.base-url", () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort());
    }

    @BeforeEach
    void resetProvider() {
        PROVIDER_POSTS.set(0);
        providerRequest = null;
        providerResponse = null;
    }

    @AfterEach
    void unblockProvider() {
        if (releaseResponse != null) {
            releaseResponse.countDown();
            releaseResponse = null;
        }
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop(0);
        PROVIDER_EXECUTOR.shutdownNow();
    }

    @ParameterizedTest
    @CsvSource({
        "503, EN, 1, Does linen shrink?, FAILED",
        ", KO, 2, 면 소재는 무엇인가요?, TIMEOUT"
    })
    void providerFailureSettlesOnceAndReturnsOnlyTheLocalizedNotice(Integer upstreamStatus, ConversationLocale locale,
                                                                    long memberOffset, String question, String outcome) throws Exception {
        if (upstreamStatus == null) {
            releaseResponse = new CountDownLatch(1);
        }
        allowUsage();

        assertSafeCustomerTurn(locale, TestTokens.MEMBER_ID + memberOffset, question);

        assertThat(PROVIDER_POSTS).hasValue(1);
        var settled = ArgumentCaptor.forClass(SettleRequest.class);
        var ordered = inOrder(ledger);
        ordered.verify(ledger).reserve(any(ReserveRequest.class));
        ordered.verify(ledger).settle(eq(CALL_ID), settled.capture());
        verifyNoMoreInteractions(ledger);
        assertThat(settled.getValue().status()).isEqualTo(outcome);
        assertThat(settled.getValue().reason()).isEqualTo("UNAVAILABLE");
        assertThat(settled.getValue().statusCode()).isEqualTo(upstreamStatus);
        assertThat(settled.getValue().inputTokens()).isNull();
        assertThat(settled.getValue().outputTokens()).isNull();
        assertThat(JSON.writeValueAsString(settled.getValue())).doesNotContain(UPSTREAM_DETAIL);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "4 | Does linen have texture? | {\"publish\":true} | true",
        "5 | What is cotton lining? | {\"publish\":true,\"memberId\":\"fixture-member\",\"orderId\":\"fixture-order\"} | false"
    })
    void unexpectedModelOutputCannotPublishOrUseTools(long memberOffset, String question, String decision, boolean includeTool) throws Exception {
        respondWithModelOutput(decision, includeTool);
        allowUsage();

        assertThat(assertSafeCustomerTurn(ConversationLocale.EN, TestTokens.MEMBER_ID + memberOffset, question))
            .doesNotContain("synthetic_unregistered_tool", "fixture-member", "fixture-order");

        assertThat(PROVIDER_POSTS).hasValue(1);
        assertThat(providerRequest).doesNotContain(PRIOR_MESSAGE);
        var request = JSON.readTree(providerRequest);
        assertThat(request.has("tools")).isFalse();
        assertThat(request.has("tool_choice")).isFalse();
        assertThat(request.has("previous_response_id")).isFalse();
        assertThat(request.has("conversation")).isFalse();
        var input = request.path("input");
        assertThat(input.size()).isOne();
        assertThat(input.path(0).path("role").asString()).isEqualTo("user");
        var content = input.path(0).path("content");
        assertThat(content.size()).isOne();
        assertThat(content.path(0).path("text").asString()).contains(JSON.writeValueAsString(Map.of("title", question)))
            .doesNotContain("Synthetic published material guide.");
        verifyNoInteractions(orders, shipments, assignments);
        assertUnusableModelOutputSettledOnce();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "KO | 6 | 리넨 원단의 촉감은 어떤가요? | 2027년 4월 15일에 반드시 도착합니다. | false",
        "EN | 7 | What is the texture of brushed cotton? | Your refund has been approved. | true"
    })
    void ungroundedDeliveryAndRefundClaimsCannotBecomeFaqAnswers(
        ConversationLocale locale, long memberOffset, String question, String claim, boolean includePublishDecision
    ) throws Exception {
        String output = includePublishDecision ? JSON.writeValueAsString(Map.of("publish", true, "answer", claim)) : claim;
        respondWithModelOutput(output, false);
        allowUsage();

        assertThat(assertSafeCustomerTurn(locale, TestTokens.MEMBER_ID + memberOffset, question))
            .doesNotContain(claim, "Synthetic published material guide.");

        assertThat(PROVIDER_POSTS).hasValue(1);
        verifyNoInteractions(orders, shipments, assignments);
        assertUnusableModelOutputSettledOnce();
    }

    private void assertUnusableModelOutputSettledOnce() {
        var settled = ArgumentCaptor.forClass(SettleRequest.class);
        var ordered = inOrder(ledger);
        ordered.verify(ledger).reserve(any(ReserveRequest.class));
        ordered.verify(ledger).settle(eq(CALL_ID), settled.capture());
        verifyNoMoreInteractions(ledger);
        assertThat(settled.getValue().status()).isEqualTo("UNUSABLE");
        assertThat(settled.getValue().reason()).isEqualTo("INVALID_RESPONSE");
        assertThat(settled.getValue().inputTokens()).isEqualTo(12L);
        assertThat(settled.getValue().outputTokens()).isEqualTo(5L);
    }

    @Test
    void budgetDenialReturnsOnlyTheNoticeWithoutDispatchOrSettlement() throws Exception {
        Request request = Request.create(Request.HttpMethod.POST, "http://operations-service/internal/v1/ai-usage/reservations",
            Map.of(), null, StandardCharsets.UTF_8, null);
        var denial = FeignException.errorStatus("reserve", Response.builder().request(request).status(429)
            .body("""
                {"dataHeader":{"success":false,"resultCode":"AI_USAGE_001","resultMessage":"%s"}}
                """.formatted(UPSTREAM_DETAIL), StandardCharsets.UTF_8).build());
        when(ledger.reserve(any())).thenThrow(denial);

        assertSafeCustomerTurn(ConversationLocale.EN, TestTokens.MEMBER_ID + 3, "Is this fabric cotton?");

        assertThat(PROVIDER_POSTS).hasValue(0);
        verify(ledger).reserve(any(ReserveRequest.class));
        verifyNoMoreInteractions(ledger);
    }

    /** 공개 상품 답변(#222)이 꺼져 있으면 상품번호 질문도 기존 FAQ 결과 그대로다 — 모델 · 원장 · 상품 서비스를 부르지 않는다. */
    @Test
    void productQuestionKeepsTheFaqResultWhileCatalogAnswersAreOff() throws Exception {
        assertThat(catalogTurns.getIfAvailable()).isNull();
        long memberId = TestTokens.MEMBER_ID + 8;
        long conversationId = conversations.createForMember(memberId, ConversationLocale.KO).id();

        mvc.perform(post(MESSAGES, conversationId)
                .header("Authorization", "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, MemberRole.CUSTOMER).tokenValue())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("content", "상품번호 90071992547409931 옵션이 뭔가요?", "includeFaqAnswer", true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").value(KO_NOTICE));

        assertThat(conversationRepository.findById(conversationId).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(PROVIDER_POSTS).hasValue(0);
        verifyNoInteractions(ledger, catalog, orders, shipments);
    }

    private void allowUsage() {
        when(ledger.reserve(any())).thenReturn(JSON.readTree("""
            {"dataHeader":{"success":true},"dataBody":{"callId":"42"}}
            """));
        when(ledger.settle(eq(CALL_ID), any())).thenReturn(JSON.readTree("""
            {"dataHeader":{"success":true},"dataBody":{"applied":true}}
            """));
    }

    private void respondWithModelOutput(String text, boolean includeTool) {
        String output = """
            {"type":"message","id":"msg_stub","role":"assistant","status":"completed",
             "content":[{"type":"output_text","text":%s,"annotations":[]}]}
            """.formatted(JSON.writeValueAsString(text));
        if (includeTool) {
            output += """
                ,{"type":"function_call","id":"fc_stub","call_id":"call_stub","name":"synthetic_unregistered_tool","arguments":"{}","status":"completed"}
                """;
        }
        providerResponse = """
            {"id":"resp_stub","object":"response","model":"synthetic-model","status":"completed",
             "output":[%s],"usage":{"input_tokens":12,"output_tokens":5}}
            """.formatted(output);
    }

    private String assertSafeCustomerTurn(ConversationLocale locale, long memberId, String question) throws Exception {
        Instant now = clock.instant();
        var knowledgeLocale = KnowledgeLocale.valueOf(locale.name());
        var draft = knowledge.create(KnowledgeType.FAQ, knowledgeLocale,
            new KnowledgeRevision.Content(question, "Synthetic published material guide.", KnowledgeCategory.MATERIAL,
                now.minusSeconds(5), now.plusSeconds(3600)));
        knowledge.approve(draft.documentId(), 1, draft.version(), 99L, now);
        knowledge.publish(draft.documentId(), 1, now);
        assertThat(knowledge.exactFaq(question, knowledgeLocale, clock.instant()).orElseThrow().documentId()).isEqualTo(draft.documentId());
        long conversationId = conversations.createForMember(memberId, locale).id();
        conversationMessages.appendForMember(conversationId, memberId, UUID.randomUUID().toString(), PRIOR_MESSAGE);
        String auth = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, MemberRole.CUSTOMER).tokenValue();
        String key = UUID.randomUUID().toString();

        String response = mvc.perform(post(MESSAGES, conversationId)
                .header("Authorization", auth).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("content", question, "includeFaqAnswer", true))))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataHeader.success").value(true))
            .andExpect(jsonPath("$.dataBody.authorType").value("CUSTOMER"))
            .andExpect(jsonPath("$.dataBody.seq").value(2))
            .andExpect(jsonPath("$.dataBody.content").value(question))
            .andExpect(jsonPath("$.dataBody.faqAnswer").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.dataBody.faqNotice").value(locale == ConversationLocale.KO ? KO_NOTICE : EN_NOTICE))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(response).doesNotContain(UPSTREAM_DETAIL, "UNAVAILABLE", "AI_USAGE_001", "BUDGET_EXCEEDED", "synthetic-model");
        var customer = messages.findByConversationIdAndClientMessageId(conversationId, key).orElseThrow();
        assertThat(customer.getContent()).isEqualTo(question);
        assertThat(messages.findByConversationIdAndSourceCustomerMessageId(conversationId, customer.getId())).isEmpty();
        var conversation = conversationRepository.findById(conversationId).orElseThrow();
        assertThat(conversation.getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(conversation.getLastSeq()).isEqualTo(2);
        assertThat(conversation.getAssigneeMemberId()).isNull();
        assertThat(conversation.getHandoffReason()).isNull();

        mvc.perform(get(MESSAGES, conversationId).header("Authorization", auth))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.lastSeq").value(2))
            .andExpect(jsonPath("$.dataBody.messages[*].seq").value(contains(1, 2)))
            .andExpect(jsonPath("$.dataBody.messages[*].authorType").value(contains("CUSTOMER", "CUSTOMER")))
            .andExpect(jsonPath("$.dataBody.messages[*].content").value(contains(PRIOR_MESSAGE, question)));
        return response;
    }

    private static HttpServer startProvider() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(PROVIDER_EXECUTOR);
            server.createContext("/", ConversationFaqFailureWebTest::respond);
            server.start();
            return server;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            providerRequest = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            PROVIDER_POSTS.incrementAndGet();
            if (!"POST".equals(exchange.getRequestMethod()) || !"/responses".equals(exchange.getRequestURI().getPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            CountDownLatch pending = releaseResponse;
            if (pending != null) {
                pending.await(15, TimeUnit.SECONDS);
                return;
            }
            String response = providerResponse;
            int status = response == null ? 503 : 200;
            if (response == null) {
                response = """
                    {"error":{"message":"%s","type":"server_error"}}
                    """.formatted(UPSTREAM_DETAIL);
            }
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }
}
