package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient.ReserveRequest;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient.SettleRequest;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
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
    "ai.read-timeout=4s", "ai.request-timeout=5s", "ai.allow-insecure-loopback=true", "ai.openai.api-key=stub-openai-key", "ai.openai.model=synthetic-model",
    "spring.datasource.url=jdbc:h2:mem:faq-failure-web;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS support"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Execution(ExecutionMode.SAME_THREAD)
class ConversationFaqFailureWebTest {

    private static final long CALL_ID = 42L;
    private static final String UPSTREAM_DETAIL = "synthetic-private-upstream-detail";
    private static final String KO_NOTICE = "자동 답변을 확인하지 못했습니다. 상담 안내를 확인해 주세요.";
    private static final String EN_NOTICE = "We could not verify an automatic answer. Please check the support guidance.";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger PROVIDER_POSTS = new AtomicInteger();
    private static final ExecutorService PROVIDER_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static volatile CountDownLatch releaseResponse;
    private static final HttpServer PROVIDER = startProvider();

    @Autowired MockMvc mvc;
    @Autowired Clock clock;
    @Autowired ConversationInternalUseCase conversations;
    @Autowired ConversationRepository conversationRepository;
    @Autowired MessageRepository messages;
    @Autowired KnowledgeProcessor knowledge;
    @MockitoBean SupportAiUsageClient ledger;
    @MockitoBean SupportAiUsageMetricsClient metricsLedger;
    @MockitoBean SupportAssignmentEligibilityClient assignments;

    /** 외부 서비스의 Feign 등록은 제외하고 각 클라이언트를 합성 응답으로 대체한다. */
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @ComponentScan(basePackages = {"com.commercefoundry.domainlayer", "com.commercefoundry.global"},
        excludeFilters = {
            @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = TestComponent.class),
            @ComponentScan.Filter(type = FilterType.REGEX,
                pattern = "com\\.commercefoundry\\.global\\.config\\.SupportServiceFeignConfig(?:\\$.*)?")
        })
    static class FixtureApplication {
    }

    @DynamicPropertySource
    static void providerAddress(DynamicPropertyRegistry registry) {
        registry.add("ai.openai.base-url", () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort());
    }

    @BeforeEach
    void clearProviderCount() {
        PROVIDER_POSTS.set(0);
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
        when(ledger.reserve(any())).thenReturn(JSON.readTree("""
            {"dataHeader":{"success":true},"dataBody":{"callId":"42"}}
            """));
        when(ledger.settle(eq(CALL_ID), any())).thenReturn(JSON.readTree("""
            {"dataHeader":{"success":true},"dataBody":{"applied":true}}
            """));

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

    private void assertSafeCustomerTurn(ConversationLocale locale, long memberId, String question) throws Exception {
        Instant now = clock.instant();
        var draft = knowledge.create(KnowledgeType.FAQ, KnowledgeLocale.valueOf(locale.name()),
            new KnowledgeRevision.Content(question, "Synthetic published material guide.", KnowledgeCategory.MATERIAL,
                now.minusSeconds(5), now.plusSeconds(3600)));
        knowledge.approve(draft.documentId(), 1, draft.version(), 99L, now);
        knowledge.publish(draft.documentId(), 1, now);
        long conversationId = conversations.createForMember(memberId, locale).id();
        String auth = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, MemberRole.CUSTOMER).tokenValue();
        String key = UUID.randomUUID().toString();

        String response = mvc.perform(post("/api/v1/support/conversations/{id}/messages", conversationId)
                .header("Authorization", auth).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("content", question, "includeFaqAnswer", true))))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataHeader.success").value(true))
            .andExpect(jsonPath("$.dataBody.authorType").value("CUSTOMER"))
            .andExpect(jsonPath("$.dataBody.seq").value(1))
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
        assertThat(conversation.getLastSeq()).isEqualTo(1);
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
            exchange.getRequestBody().readAllBytes();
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
            byte[] body = """
                {"error":{"message":"%s","type":"server_error"}}
                """.formatted(UPSTREAM_DETAIL).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(503, body.length);
            exchange.getResponseBody().write(body);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }
}
