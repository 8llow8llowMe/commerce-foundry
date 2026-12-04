package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.CostKey;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Costs;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.FeeAvailability;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {"operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:margin-source-http;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ContributionMarginSourceClientAdapterTest {

    private static final String COST_PATH = "/internal/v1/sku-costs/query";
    private static final String FEE_PATH = "/internal/v1/settlements/payment-fees";
    private static final Instant AT = Instant.parse("2026-12-01T00:00:00.123456Z");
    private static final WireMockServer SERVER = start();

    @Autowired
    ContributionMarginSourcesPort source;
    @Autowired
    CircuitBreakerRegistry circuits;

    @DynamicPropertySource
    static void urls(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.contributionMarginSkuCostClient.url", SERVER::baseUrl);
        registry.add("spring.cloud.openfeign.client.config.contributionMarginPaymentFeeClient.url", SERVER::baseUrl);
    }

    @BeforeEach
    void reset() {
        SERVER.resetAll();
        circuits.circuitBreaker("product-service").reset();
        circuits.circuitBreaker("payment-service").reset();
    }

    @AfterAll
    static void close() {
        SERVER.stop();
    }

    @Test
    @DisplayName("원가 API의 키·0원·빈 목록·없는 SKU를 구분하며 product 전용 토큰을 쓴다")
    void costs() {
        var key = new CostKey(101, AT);
        var empty = new CostKey(102, AT);
        var omitted = new CostKey(103, AT);
        SERVER.stubFor(post(urlEqualTo(COST_PATH)).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(success("""
            {"items":[{"skuId":"101","at":"2026-12-01T00:00:00.123456Z","costs":[{"costType":{"code":"GOODS","name":"원가"},
            "amount":{"amount":0,"currency":"USD"},"effectiveFrom":"2026-12-01T00:00:00Z","recordedAt":"2026-12-01T00:01:00Z"}]},
            {"skuId":"102","at":"2026-12-01T00:00:00.123456Z","costs":[]}]}
            """))));

        var results = source.findCosts(List.of(key, empty, omitted));

        assertThat(results.get(key).goods().amount()).isEqualTo(Money.zero(CurrencyCode.USD));
        assertThat(results.get(empty)).isEqualTo(new Costs(null, null));
        assertThat(results).doesNotContainKey(omitted);
        var request = SERVER.findAll(postRequestedFor(urlEqualTo(COST_PATH)).withRequestBody(equalToJson("""
            {"items":[{"skuId":101,"at":"2026-12-01T00:00:00.123456Z"},{"skuId":102,"at":"2026-12-01T00:00:00.123456Z"},
            {"skuId":103,"at":"2026-12-01T00:00:00.123456Z"}]}
            """))).getFirst();
        assertToken(request.getHeader("Authorization"), "product-service");
    }

    @Test
    @DisplayName("수수료 0·음수 잠정·미확보·누락을 구분하며 payment 전용 토큰을 쓴다")
    void fees() {
        respondFees(success("""
            {"settlementEnabled":true,"items":[
            {"paymentId":"1","feeStatus":{"code":"CONFIRMED"},"feeAmount":{"amount":0,"currency":"KRW"}},
            {"paymentId":"2","feeStatus":{"code":"PROVISIONAL"},"feeAmount":{"amount":-5,"currency":"USD"}},
            {"paymentId":"3","feeStatus":{"code":"UNAVAILABLE"},"feeAmount":null}]}
            """));

        var results = source.findPaymentFees(List.of(1L, 2L, 3L, 4L));

        assertThat(results.get(1L).fee().amount()).isZero();
        assertThat(results.get(2L).fee().amount()).isEqualTo(-5L);
        assertThat(results.get(2L).fee().status()).isEqualTo(FeeStatus.PROVISIONAL);
        assertThat(results.get(3L).availability()).isEqualTo(FeeAvailability.PROVIDED);
        assertThat(results.get(3L).fee().status()).isEqualTo(FeeStatus.UNAVAILABLE);
        assertThat(results.get(4L).availability()).isEqualTo(FeeAvailability.PAYMENT_OMITTED);
        var request = SERVER.findAll(getRequestedFor(urlPathEqualTo(FEE_PATH)).withQueryParam("ids", equalTo("1"))).getFirst();
        assertThat(request.queryParameter("ids").values()).containsExactly("1", "2", "3", "4");
        assertToken(request.getHeader("Authorization"), "payment-service");
    }

    @Test
    @DisplayName("플래그 OFF는 미확정 수수료가 아닌 미확보다")
    void settlementDisabled() {
        respondFees(success("{\"settlementEnabled\":false,\"items\":[]}"));
        var result = source.findPaymentFees(List.of(1L)).get(1L);
        assertThat(result.availability()).isEqualTo(FeeAvailability.SETTLEMENT_DISABLED);
        assertThat(result.fee().status()).isEqualTo(FeeStatus.UNAVAILABLE);
        assertThat(result.fee().amount()).isNull();
    }

    @Test
    @DisplayName("다른 원가 시각과 중복 응답을 내놓는 원천을 거절한다")
    void rejectsInvalidCostKeys() {
        String row = "{\"skuId\":\"101\",\"at\":\"2026-12-01T00:00:00.123456Z\",\"costs\":[]}";
        for (String invalid : List.of(row.replace("123456", "123457"), row + "," + row)) {
            SERVER.resetAll();
            SERVER.stubFor(post(urlEqualTo(COST_PATH)).willReturn(aResponse().withHeader("Content-Type", "application/json")
                .withBody(success("{\"items\":[" + invalid + "]}"))));
            assertFailure(() -> source.findCosts(List.of(new CostKey(101, AT))), Kind.REJECTED);
        }
    }

    @Test
    @DisplayName("누락되거나 소수인 원가를 0으로 강제 변환하지 않는다")
    void rejectsNonIntegralCosts() {
        for (String amount : List.of("{\"currency\":\"KRW\"}", "{\"amount\":-0.9,\"currency\":\"KRW\"}")) {
            SERVER.resetAll();
            SERVER.stubFor(post(urlEqualTo(COST_PATH)).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(success("""
                {"items":[{"skuId":"101","at":"2026-12-01T00:00:00.123456Z","costs":[{"costType":{"code":"GOODS"},
                "amount":%s,"effectiveFrom":"2026-12-01T00:00:00Z","recordedAt":"2026-12-01T00:01:00Z"}]}]}
                """.formatted(amount)))));
            assertFailure(() -> source.findCosts(List.of(new CostKey(101, AT))), Kind.REJECTED);
        }
    }

    @Test
    @DisplayName("수수료 응답의 다른 결제 키, 중복, 금액 누락과 조회 장애를 0으로 바꾸지 않는다")
    void rejectsInvalidFeesAndDistinguishesOutage() {
        String row = "{\"paymentId\":\"1\",\"feeStatus\":{\"code\":\"CONFIRMED\"},\"feeAmount\":{\"amount\":0,\"currency\":\"KRW\"}}";
        for (String invalid : List.of(row.replace("\"1\"", "\"2\""), row + "," + row, row.replace("\"amount\":0,", ""), row.replace("\"amount\":0", "\"amount\":0.9"),
            row.replace("\"amount\":0", "\"amount\":9223372036854775808"), row.replace("\"amount\":0", "\"amount\":\"0\""))) {
            SERVER.resetAll();
            respondFees(success("{\"settlementEnabled\":true,\"items\":[" + invalid + "]}"));
            assertFailure(() -> source.findPaymentFees(List.of(1L)), Kind.REJECTED);
        }
        SERVER.resetAll();
        respondFees("{");
        assertFailure(() -> source.findPaymentFees(List.of(1L)), Kind.REJECTED);
        SERVER.resetAll();
        SERVER.stubFor(get(urlPathEqualTo(FEE_PATH)).willReturn(aResponse().withStatus(503).withBody("SYNTHETIC_PRIVATE_BODY")));
        assertFailure(() -> source.findPaymentFees(List.of(1L)), Kind.UNAVAILABLE);
    }

    private static void assertFailure(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, Kind kind) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ContributionMarginSourceFailure.class, failure -> {
            assertThat(failure.kind()).isEqualTo(kind);
            assertThat(failure).hasMessage(kind.name()).hasNoCause();
        });
    }

    private static void assertToken(String authorization, String audience) {
        var jwt = InternalTokenDecoderFactory.create(TestServiceTokens.properties(audience), Clock.systemUTC()).decode(authorization.substring(7));
        assertThat(jwt.getAudience()).containsExactly(audience);
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("operations-service");
    }

    private static WireMockServer start() {
        var server = new WireMockServer(wireMockConfig().dynamicPort());
        server.start();
        return server;
    }

    private static void respondFees(String body) {
        SERVER.stubFor(get(urlPathEqualTo(FEE_PATH)).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static String success(String data) {
        return "{\"dataHeader\":{\"success\":true},\"dataBody\":" + data + "}";
    }
}
