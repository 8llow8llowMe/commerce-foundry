package com.commercefoundry.domainlayer.product.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationListClient;
import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationListClient.Lookup;
import com.commercefoundry.domainlayer.product.adapter.out.client.support.StockReorderExplanationListResponseSupport;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderExplanationQueryResult;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import com.commercefoundry.security.support.TestServiceTokens;
import com.nimbusds.jwt.SignedJWT;
import feign.Feign;
import feign.Request;
import feign.Response;
import feign.Target;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import tools.jackson.databind.json.JsonMapper;

class StockReorderExplanationListClientAdapterTest {

    private static final Instant GENERATION = Instant.parse("2026-12-06T00:00:00.123456Z");
    private static final Instant GENERATED = GENERATION.plusSeconds(5);
    private static final long SKU = 9_007_199_254_740_993L;
    private static final Lookup LOOKUP = new Lookup(GENERATION.toString(), List.of(SKU, SKU + 1), 79);
    private static final String ITEM = """
        {"skuId":"9007199254740993","explanation":"저장 설명","generatedAt":"2026-12-06T00:00:05.123456Z"}
        """;

    private final StockReorderExplanationListClient client = mock(StockReorderExplanationListClient.class);
    private final CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
        .slidingWindowSize(2).minimumNumberOfCalls(2).build());
    private final StockReorderExplanationListClientAdapter adapter = new StockReorderExplanationListClientAdapter(client,
        new StockReorderExplanationListResponseSupport(registry));

    @Test
    void acceptsOnlyRowsForTheRequestedGenerationAndSku() {
        stub(200, body(GENERATION, "[" + ITEM + "]"));
        assertThat(find()).containsOnlyKeys(SKU)
            .containsEntry(SKU, new StockReorderExplanationQueryResult("저장 설명", GENERATED));
    }

    @Test
    void hidesOlderGenerationAndUnavailableOperations() {
        stub(200, body(GENERATION.minusNanos(1_000), "[" + ITEM + "]"));
        assertThat(find()).isEmpty();
        stub(503, body(GENERATION, "[" + ITEM + "]"));
        assertThat(find()).isEmpty();
    }

    @Test
    void transportFailureDropsOnlyTheOptionalResult() {
        when(client.findVisible(LOOKUP)).thenThrow(new IllegalStateException("synthetic diagnostic"));
        assertThat(find()).isEmpty();
        verify(client).findVisible(LOOKUP);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"skuId\":9007199254740993,\"explanation\":\"저장 설명\",\"generatedAt\":\"2026-12-06T00:00:05.123456Z\"}",
        "{\"skuId\":\"123\",\"explanation\":\"저장 설명\",\"generatedAt\":\"2026-12-06T00:00:05.123456Z\"}",
        "{\"skuId\":\"9007199254740993\",\"explanation\":\"저장 설명\",\"generatedAt\":\"2026-12-05T00:00:00.123456Z\"}",
        "{\"skuId\":\"9007199254740993\",\"explanation\":\"저장 설명\",\"generatedAt\":null}"
    })
    void hidesMalformedForeignAndPredatingRows(String item) {
        stub(200, body(GENERATION, "[" + item + "]"));
        assertThat(find()).isEmpty();
    }

    @Test
    void ambiguousDuplicateRowsAndUnboundedPayloadsAreRejected() {
        stub(200, body(GENERATION, "[" + ITEM + "," + ITEM + "]"));
        assertThat(find()).isEmpty();
        stub(200, body(GENERATION, "[" + ITEM.replace("저장 설명", "x".repeat(256 * 1024)) + "]"));
        assertThat(find()).isEmpty();
    }

    @Test
    void repeatedServerFailuresOpenOnlyTheExplanationCircuitAndSkipLaterCalls() {
        stub(503, "");
        assertThat(find()).isEmpty();
        assertThat(find()).isEmpty();
        assertThat(find()).isEmpty();
        verify(client, times(2)).findVisible(LOOKUP);
        assertThat(registry.circuitBreaker(StockReorderExplanationListResponseSupport.CIRCUIT_BREAKER).getState().name()).isEqualTo("OPEN");
    }

    @Test
    void feignSendsIsoGenerationAndExactNumericIdsUnderAServiceToken() throws Exception {
        var settings = new StockReorderExplanationListClient.Settings();
        var captured = new AtomicReference<Request>();
        var json = JsonMapper.builder().build();
        assertThat(StockReorderExplanationListClient.class.getAnnotation(FeignClient.class).configuration())
            .contains(InternalFeignClientConfiguration.class);
        var issuer = TestServiceTokens.issuer("product-service", GENERATION);
        var transport = Feign.builder().contract(new SpringMvcContract())
            .options(settings.reorderExplanationListOptions()).retryer(settings.reorderExplanationListRetryer())
            .requestInterceptor(template -> template.header("Authorization", "Bearer synthetic-operator-token"))
            .addCapability(new InternalFeignClientConfiguration().internalServiceTokenCapability(issuer))
            .encoder((object, type, template) -> template.body(json.writeValueAsBytes(object), StandardCharsets.UTF_8))
            .client((request, options) -> {
                captured.set(request);
                assertThat(options.connectTimeoutMillis()).isEqualTo(250);
                assertThat(options.readTimeoutMillis()).isEqualTo(750);
                assertThat(options.isFollowRedirects()).isFalse();
                return Response.builder().request(request).status(200).body(body(GENERATION, "[" + ITEM + "]"), StandardCharsets.UTF_8).build();
            }).target(new Target.HardCodedTarget<>(StockReorderExplanationListClient.class, "operations-service", "http://operations-service"));
        var actual = new StockReorderExplanationListClientAdapter(transport, new StockReorderExplanationListResponseSupport(registry));

        assertThat(actual.findVisible(GENERATION, LOOKUP.skuIds(), LOOKUP.requestedByMemberId())).containsKey(SKU);
        var request = captured.get();
        assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
        assertThat(request.url()).endsWith("/internal/v1/reorder-explanations/results");
        var payload = json.readTree(request.body());
        assertThat(payload.path("calculatedAt").stringValue()).isEqualTo(GENERATION.toString());
        assertThat(payload.path("skuIds").get(0).isIntegralNumber()).isTrue();
        assertThat(payload.path("skuIds").get(0).longValue()).isEqualTo(SKU);
        assertThat(payload.path("requestedByMemberId").longValue()).isEqualTo(LOOKUP.requestedByMemberId());
        var headers = request.headers().get("Authorization");
        assertThat(headers).hasSize(1);
        var token = SignedJWT.parse(headers.iterator().next().substring("Bearer ".length()));
        assertThat(token.getJWTClaimsSet().getIssuer()).isEqualTo("product-service");
        assertThat(token.getJWTClaimsSet().getAudience()).containsExactly("operations-service");
    }

    private Map<Long, StockReorderExplanationQueryResult> find() {
        return adapter.findVisible(GENERATION, LOOKUP.skuIds(), LOOKUP.requestedByMemberId());
    }

    private static String body(Instant generation, String items) {
        return """
            {"dataHeader":{"success":true},"dataBody":{"calculatedAt":"%s","items":%s}}
            """.formatted(generation, items);
    }

    private void stub(int status, String body) {
        var request = Request.create(Request.HttpMethod.POST, "http://operations-service/internal/v1/reorder-explanations/results",
            Map.of(), null, StandardCharsets.UTF_8, null);
        when(client.findVisible(LOOKUP)).thenReturn(Response.builder().request(request).status(status).body(body, StandardCharsets.UTF_8).build());
    }
}
