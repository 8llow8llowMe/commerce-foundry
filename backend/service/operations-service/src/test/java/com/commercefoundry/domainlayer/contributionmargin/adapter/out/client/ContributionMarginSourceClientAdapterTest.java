package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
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

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison.Rejection;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.Gap;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Decision;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.RecordedResult;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Status;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.CostKey;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Costs;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.FeeAvailability;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortObservationProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginOrderCohortProcessor;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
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

    private static final String APPROVAL_PATH = "/internal/v1/payments/approved-cohort";
    private static final String OBSERVATION_PATH = "/internal/v1/orders/contribution-cohort-observations/query";
    private static final String ORDER_PATH = "/internal/v1/orders/sales-lines";
    private static final String COST_PATH = "/internal/v1/sku-costs/query";
    private static final String FEE_PATH = "/internal/v1/settlements/payment-fees";
    private static final Instant AT = Instant.parse("2026-12-01T00:00:00.123456Z");
    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00.123455Z");
    private static final Instant TO = Instant.parse("2026-12-02T00:00:00.654321Z");
    private static final Query USD_QUERY = new Query(FROM, TO, CurrencyCode.USD);
    private static final WireMockServer SERVER = start();

    @Autowired
    ContributionMarginSourcesPort source;
    @Autowired
    ContributionMarginOrderCohortSourcePort orderCohort;
    @Autowired
    ContributionMarginOrderCohortProcessor cohort;
    @Autowired
    ContributionMarginCohortObservationProcessor observations;
    @Autowired
    CircuitBreakerRegistry circuits;

    @DynamicPropertySource
    static void urls(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.contributionMarginOrderSourceClient.url", SERVER::baseUrl);
        registry.add("spring.cloud.openfeign.client.config.contributionMarginOrderCohortSourceClient.url", SERVER::baseUrl);
        registry.add("spring.cloud.openfeign.client.config.contributionMarginPaymentApprovalSourceClient.url", SERVER::baseUrl);
        registry.add("spring.cloud.openfeign.client.config.contributionMarginSkuCostClient.url", SERVER::baseUrl);
        registry.add("spring.cloud.openfeign.client.config.contributionMarginPaymentFeeClient.url", SERVER::baseUrl);
    }

    @BeforeEach
    void reset() {
        SERVER.resetAll();
        circuits.circuitBreaker("order-service").reset();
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

    @Test
    @DisplayName("동시각의 반영 ID로 계속 조회하고 마지막 페이지가 50건이어도 명시적 null에서 완료한다")
    void loadsFullCohort() {
        respondOrders(null, page(krwRows(1), cursor(501, AT)));
        respondOrders("501", page(krwRows(51), cursor(551, AT)));
        respondOrders("551", page(krwRows(101), "null"));
        respondOrderCosts(CurrencyCode.KRW);
        respondFees(success("""
            {"settlementEnabled":true,"items":[{"paymentId":"1001","feeStatus":{"code":"CONFIRMED"},"feeAmount":{"amount":0,"currency":"KRW"}}]}
            """));
        SERVER.stubFor(get(urlPathEqualTo(FEE_PATH)).withQueryParam("ids", equalTo("1101"))
            .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(success("""
                {"settlementEnabled":true,"items":[]}
                """))));

        var result = cohort.load(new Query(FROM, TO, CurrencyCode.KRW));

        assertThat(result).extracting(snapshot -> snapshot.order().orderId()).containsExactlyElementsOf(LongStream.rangeClosed(1, 150).boxed().toList());
        assertThat(result.getFirst().calculationInput()).isPresent();
        assertThat(result.getLast().gaps()).containsExactly(Gap.FEE_UNAVAILABLE);
        var requests = SERVER.findAll(getRequestedFor(urlPathEqualTo(ORDER_PATH))
            .withQueryParam("from", equalTo(FROM.toString())).withQueryParam("to", equalTo(TO.toString()))
            .withQueryParam("currency", equalTo("KRW")).withQueryParam("size", equalTo("50")));
        assertThat(requests).hasSize(3).allSatisfy(request -> assertToken(request.getHeader("Authorization"), "order-service"));
        SERVER.verify(1, getRequestedFor(urlPathEqualTo(ORDER_PATH)).withQueryParam("afterApprovedAt", absent()).withQueryParam("afterApprovalId", absent()));
        for (String after : List.of("501", "551")) {
            SERVER.verify(1, getRequestedFor(urlPathEqualTo(ORDER_PATH))
                .withQueryParam("afterApprovedAt", equalTo(AT.toString())).withQueryParam("afterApprovalId", equalTo(after)));
        }
        SERVER.verify(1, postRequestedFor(urlPathEqualTo(COST_PATH)).withRequestBody(equalToJson("""
            {"items":[{"skuId":101,"at":"2026-12-01T00:00:00.123456Z"}]}
            """)));
        SERVER.verify(2, getRequestedFor(urlPathEqualTo(FEE_PATH)));
    }

    @Test
    @DisplayName("첫 요청에 통화와 커서를 생략하고 승인 주문이 없으면 원가·수수료를 읽지 않는다")
    void loadsEmptyCohortWithoutOtherSources() {
        respondOrders(null, page("", "null"));

        assertThat(cohort.load(new Query(FROM, TO, null))).isEmpty();

        SERVER.verify(1, getRequestedFor(urlPathEqualTo(ORDER_PATH)).withQueryParam("currency", absent())
            .withQueryParam("afterApprovedAt", absent()).withQueryParam("afterApprovalId", absent()));
        assertNoCostsOrFees();
    }

    @Test
    @DisplayName("실제 재입고 미확인, SKU 없음, 잠정 또는 누락 수수료의 사유를 보존한다")
    void preservesTypedGaps() {
        String refund = """
            {"claimId":"5501","kind":"RETURN","recordedRefund":{"amount":230,"currency":"USD"},"returnDeduction":{"amount":20,"currency":"USD"},
            "restockState":"UNKNOWN","lines":[{"lineId":"2001","quantity":1,"restockedQuantity":null}]}
            """;
        String resultWithRefund = orderRow(1).replace("\"refunds\":[]", "\"refunds\":[" + refund + "]");
        String resultWithoutSku = orderRow(2).replace("\"skuId\":\"101\"", "\"skuId\":null");
        respondOrders(null, page(resultWithRefund + "," + resultWithoutSku, "null"));
        respondOrderCosts(CurrencyCode.USD);
        respondFees(success("""
            {"settlementEnabled":true,"items":[{"paymentId":"1001","feeStatus":{"code":"PROVISIONAL"},"feeAmount":{"amount":4,"currency":"USD"}}]}
            """));

        var result = cohort.load(USD_QUERY);

        assertThat(result).hasSize(2);
        var refunded = result.getFirst();
        assertThat(refunded.gaps()).containsExactlyInAnyOrder(Gap.RETURN_RESTOCK_UNKNOWN, Gap.FEE_PROVISIONAL);
        assertThat(refunded.order().refundFacts().lines()).singleElement().satisfies(line -> assertThat(line.restockedQuantity()).isNull());
        assertThat(refunded.order().refundFacts().netShippingRevenue()).isEqualTo(Money.of(100, CurrencyCode.USD));
        assertThat(refunded.order().refundFacts().returnDeductionRevenue()).isEqualTo(Money.of(20, CurrencyCode.USD));
        assertThat(refunded.paymentFee().fee().amount()).isEqualTo(4L);
        assertThat(result.getLast().gaps()).contains(Gap.SKU_MISSING, Gap.FEE_UNAVAILABLE);
        assertThat(result).allSatisfy(snapshot -> assertThat(snapshot.calculationInput()).isEmpty());
    }

    @Test
    @DisplayName("다음 페이지 조건과 응답 순서를 위반하면 원가·수수료 조회 전에 거절한다")
    void rejectsInvalidFirstPage() {
        for (String data : List.of(
            "{\"orders\":[]}",
            page(orderRow(1), cursor(501, AT)),
            page(orderRows(1, 51), "null"),
            page(orderRows(1, 50), cursor(1, AT)),
            page(orderRows(1, 50), cursor(501, AT.plus(1, ChronoUnit.MICROS))),
            page(orderRow(1).replace(AT.toString(), TO.toString()), "null"),
            page(orderRow(1).replace(AT.toString(), "2026-12-01T00:00:00.123456001Z"), "null"),
            page(orderRow(1) + "," + orderRow(2).replace(AT.toString(), FROM.toString()), "null")
        )) {
            reset();
            respondOrders(null, data);
            assertFailure(() -> cohort.load(USD_QUERY), Kind.REJECTED);
            assertNoCostsOrFees();
        }
    }

    @Test
    @DisplayName("후속 빈 페이지, 중복 키, 승인 시각 역행과 같은 시각의 커서 역행을 거절한다")
    void rejectsInvalidContinuation() {
        Instant laterAt = AT.plus(1, ChronoUnit.MICROS);
        for (String nextData : List.of(
            page("", "null"),
            page(orderRow(1), "null"),
            page(orderRow(51).replace("\"1051\"", "\"1001\""), "null"),
            page(orderRow(51).replace(AT.toString(), FROM.toString()), "null"),
            page(orderRows(51, 50), cursor(501, AT)),
            page(orderRows(51, 50), cursor(500, AT)),
            page(orderRows(51, 50), cursor(550, AT)),
            page(orderRows(51, 50).replace(AT.toString(), laterAt.toString()), cursor(501, laterAt))
        )) {
            reset();
            respondOrders(null, page(orderRows(1, 50), cursor(501, AT)));
            respondOrders("501", nextData);
            assertFailure(() -> cohort.load(USD_QUERY), Kind.REJECTED);
            SERVER.verify(2, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
            assertNoCostsOrFees();
        }
    }

    @Test
    @DisplayName("최대 승인 반영 ID 뒤에 같은 시각의 종단 행이 있으면 거절한다")
    void rejectsTerminalRowAtExhaustedApprovalId() {
        respondOrders(null, page(orderRows(1, 50), cursor(Long.MAX_VALUE, AT)));
        respondOrders(Long.toString(Long.MAX_VALUE), page(orderRow(51), "null"));

        assertFailure(() -> cohort.load(USD_QUERY), Kind.REJECTED);

        SERVER.verify(2, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
        assertNoCostsOrFees();
    }

    @Test
    @DisplayName("중복 next와 뒤따르는 JSON 또는 문자열 success를 포함한 성공 응답을 거절한다")
    void rejectsAmbiguousSuccessEnvelope() {
        String valid = success(page(orderRows(51, 50), "null"));
        String duplicateNext = success(page(orderRows(51, 50), cursor(551, AT) + ",\"next\":null"));
        assertLaterHttpFailure(200, duplicateNext, Kind.REJECTED);
        assertLaterHttpFailure(200, valid + "{}", Kind.REJECTED);
        assertLaterHttpFailure(200, valid.replace("\"success\":true", "\"success\":\"true\""), Kind.REJECTED);
    }

    @Test
    @DisplayName("식별자, 통화, 금액 및 수량의 타입과 주문 금액 합계를 검증한다")
    void rejectsInvalidOrderFacts() {
        String row = orderRow(1);
        for (String invalid : List.of(
            row.replace("\"orderId\":\"1\"", "\"orderId\":1"),
            row.replace("\"orderId\":\"1\"", "\"orderId\":\"01\""),
            row.replace("\"skuId\":\"101\",", ""),
            row.replace("\"USD\"", "\"usd\""),
            row.replace("\"USD\"", "\"KRW\""),
            row.replace("\"amount\":250,\"currency\":\"USD\"", "\"amount\":250,\"currency\":\"KRW\""),
            row.replace("\"amount\":1000", "\"amount\":1000.0"),
            row.replace("\"amount\":1000", "\"amount\":\"1000\""),
            row.replace("\"amount\":1000", "\"amount\":9223372036854775808"),
            row.replace("\"amount\":250", "\"amount\":9223372036854775807"),
            row.replace("\"quantity\":4", "\"quantity\":\"4\""),
            row.replace("\"quantity\":4", "\"quantity\":4.0"),
            row.replace("\"quantity\":4", "\"quantity\":2147483648"),
            row.replace("\"amount\":1100", "\"amount\":1099")
        )) {
            reset();
            respondOrders(null, page(invalid, "null"));
            assertFailure(() -> cohort.load(USD_QUERY), Kind.REJECTED);
            assertNoCostsOrFees();
        }
    }

    @Test
    @DisplayName("후속 응답의 원자료 불일치, 거절과 디코드 실패를 조회 장애와 구분한다")
    void laterHttpFailureStopsAssembly() {
        String inconsistent = orderError("false", "ORDER_067");
        assertLaterHttpFailure(500, inconsistent, Kind.REJECTED);
        assertThat(circuits.circuitBreaker("order-service").getMetrics().getNumberOfFailedCalls()).isZero();
        assertLaterHttpFailure(500, orderError("false", "ORDER_001"), Kind.UNAVAILABLE);
        assertThat(circuits.circuitBreaker("order-service").getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertLaterHttpFailure(500, orderError("\"false\"", "ORDER_067"), Kind.UNAVAILABLE);
        assertLaterHttpFailure(500, inconsistent + "{}", Kind.UNAVAILABLE);
        assertLaterHttpFailure(500, "{SYNTHETIC_PRIVATE_BODY", Kind.UNAVAILABLE);
        assertLaterHttpFailure(503, orderError("false", "ORDER_068"), Kind.UNAVAILABLE);
        assertLaterHttpFailure(403, "{SYNTHETIC_PRIVATE_BODY", Kind.REJECTED);
        assertLaterHttpFailure(200, "{SYNTHETIC_PRIVATE_BODY", Kind.REJECTED);
    }

    @Test
    @DisplayName("열린 주문 서킷은 미가용으로 분류하고 네트워크 호출을 시작하지 않는다")
    void openCircuit() {
        circuits.circuitBreaker("order-service").transitionToOpenState();

        assertFailure(() -> cohort.load(USD_QUERY), Kind.UNAVAILABLE);

        SERVER.verify(0, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
        assertNoCostsOrFees();
    }

    @Test
    @DisplayName("조회 기간은 허용 시각과 마이크로초 정밀도, 최대 31일을 지킨다")
    void validatesQueryBounds() {
        Instant epoch = Instant.EPOCH;
        Instant limit = Instant.parse("9999-12-31T23:59:59.999999Z");
        Instant month = epoch.plus(31, ChronoUnit.DAYS);
        assertThat(new Query(epoch, month, CurrencyCode.KRW).contains(epoch)).isTrue();
        assertThat(new Query(limit.minus(1, ChronoUnit.MICROS), limit, null).contains(limit)).isFalse();
        assertThatThrownBy(() -> new Query(epoch.minus(1, ChronoUnit.MICROS), month, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Query(epoch, epoch, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Query(month, epoch, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Query(epoch, month.plus(1, ChronoUnit.MICROS), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Query(epoch.plusNanos(1), month, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Query(limit, limit.plus(1, ChronoUnit.MICROS), null)).isInstanceOf(IllegalArgumentException.class);
        SERVER.verify(0, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
    }

    private void assertLaterHttpFailure(int status, String body, Kind kind) {
        reset();
        respondOrders(null, page(orderRows(1, 50), cursor(501, AT)));
        SERVER.stubFor(orderRequest("501").willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)));
        assertFailure(() -> cohort.load(USD_QUERY), kind);
        SERVER.verify(2, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
        assertNoCostsOrFees();
    }

    @Test
    @DisplayName("결제 1,000건을 두 페이지로 모두 읽어 단일 주문 스냅숏과 정확히 일치하면 완결로 판정하고 관측을 함께 돌려준다")
    void completesOnlyWhenEveryReferenceMatchesTheOrderSnapshot() {
        var references = LongStream.rangeClosed(1, 1000).mapToObj(id -> reference(id, id + 1000)).toList();
        respondApprovalPage(null, 200, approvals(USD_QUERY, approvalRows(1, 500), approvalCursor(1500, AT)));
        respondApprovalPage("1500", 200, approvals(USD_QUERY, approvalRows(501, 500)));
        String zeroShipping = orderRow(1).replace("\"shippingFee\":{\"amount\":100", "\"shippingFee\":{\"amount\":0")
            .replace("\"totalAmount\":{\"amount\":1100", "\"totalAmount\":{\"amount\":1000");
        String paid = zeroShipping + "," + orderRows(2, 999);
        String body = observation(USD_QUERY, paid, appliedDecisions(references)).replace(TO.plusNanos(1).toString(), TO.plusNanos(3).toString());
        respondCohort(200, success(body));

        var comparison = observations.observe(USD_QUERY);
        assertThat(comparison.rejections()).isEmpty();
        assertThat(comparison.isComplete()).isTrue();
        assertThat(comparison.observation().expectedDecisions()).extracting(Decision::reference).isEqualTo(references);
        assertThat(comparison.observation().paidOrders()).hasSize(1000);
        assertThat(comparison.observation().readStartedAt()).isEqualTo(TO.plusNanos(3));

        var request = SERVER.findAll(getRequestedFor(urlPathEqualTo(APPROVAL_PATH)).withQueryParam("from", equalTo(FROM.toString()))
            .withQueryParam("to", equalTo(TO.toString())).withQueryParam("currency", equalTo("USD"))
            .withQueryParam("afterApprovedAt", equalTo(AT.toString())).withQueryParam("afterPaymentId", equalTo("1500"))).getFirst();
        assertToken(request.getHeader("Authorization"), "payment-service");
        SERVER.verify(2, getRequestedFor(urlPathEqualTo(APPROVAL_PATH)).withQueryParam("afterApprovedAt", absent()).withQueryParam("afterPaymentId", absent()));
        var orderRequests = SERVER.findAll(postRequestedFor(urlEqualTo(OBSERVATION_PATH)).withRequestBody(equalToJson("""
            {"from":"%s","to":"%s","currency":"USD","expectedApprovals":[%s]}
            """.formatted(FROM, TO, references.stream().map(ContributionMarginSourceClientAdapterTest::wireReference).collect(Collectors.joining(","))))));
        assertThat(orderRequests).singleElement().satisfies(order -> assertToken(order.getHeader("Authorization"), "order-service"));
        assertCompositionCalls(4, 1);
    }

    @Test
    @DisplayName("식별자 치환과 승인 시각·통화의 불일치를 같은 건수로 숨기지 않는다")
    void comparesPairsInsteadOfCountsOrIndependentIds() {
        Query all = new Query(FROM, TO, null);
        var expected = List.of(reference(1, 1001), reference(2, 1002));
        respondApprovals(200, success(approvals(all, approvalRows(1, 2))));
        String first = orderRow(1);
        String second = orderRow(2);
        List<String> mismatches = List.of(
            first.replace("\"1001\"", "\"1002\"") + "," + second.replace("\"1002\"", "\"1001\""),
            first.replace(AT.toString(), FROM.toString()) + "," + second,
            first + "," + second.replace("\"USD\"", "\"KRW\"")
        );
        List<String> decisions = List.of(
            noEvidence(expected.getFirst(), "REFERENCE_MISMATCH") + "," + noEvidence(expected.getLast(), "REFERENCE_MISMATCH"),
            noEvidence(expected.getFirst(), "REFERENCE_MISMATCH") + "," + appliedDecisions(List.of(expected.getLast())),
            appliedDecisions(List.of(expected.getFirst())) + "," + noEvidence(expected.getLast(), "REFERENCE_MISMATCH")
        );
        for (int index = 0; index < mismatches.size(); index++) {
            respondCohort(200, success(observation(all, mismatches.get(index), decisions.get(index))));
            assertThat(observations.observe(all).rejections()).containsExactly(Rejection.APPROVALS_MISMATCH);
        }
        respondCohort(200, success(observation(all, second + "," + first, appliedDecisions(expected))));
        assertComplete(all);
        SERVER.verify(8, getRequestedFor(urlPathEqualTo(APPROVAL_PATH)).withQueryParam("currency", absent()));
        assertCompositionCalls(8, 4);
    }

    @Test
    @DisplayName("미관측·복원 기록이 있는 최초 거절·예상 밖 PAID를 각각 보류 사유로 남긴다")
    void distinguishesObservedDifferencesWithoutConfirmingExclusions() {
        var received = reference(1, 1001);
        var missing = reference(2, 1002);
        var restored = reference(3, 1003);
        respondApprovals(200, success(approvals(USD_QUERY, approvalRows(1, 3))));
        String decisions = appliedDecisions(List.of(received)) + "," + noEvidence(missing, "UNOBSERVED") + ","
            + decision(restored, "REJECTION_RECORDED", "\"3001\"", "\"REJECTED_ORDER_CANCELED\"", true, "\"" + TO + "\"");
        respondCohort(200, success(observation(USD_QUERY, orderRow(1) + "," + orderRow(4), decisions)));

        assertThat(observations.observe(USD_QUERY).rejections()).containsExactlyInAnyOrder(Rejection.APPROVALS_MISMATCH,
            Rejection.APPROVALS_UNOBSERVED, Rejection.ORDER_REJECTION_UNVERIFIED);
        assertCompositionCalls(2, 1);
    }

    @Test
    @DisplayName("양쪽 0건은 완결이지만 빈 결제 목록에 추가 PAID가 있으면 보류한다")
    void completesEmptyCohortOnlyWithoutExtraPaidOrders() {
        respondApprovals(200, success(approvals(USD_QUERY, "")));
        respondCohort(200, success(observation(USD_QUERY, "", "")));
        assertComplete(USD_QUERY);
        SERVER.verify(1, postRequestedFor(urlEqualTo(OBSERVATION_PATH)).withRequestBody(equalToJson("""
            {"from":"%s","to":"%s","currency":"USD","expectedApprovals":[]}
            """.formatted(FROM, TO))));

        respondCohort(200, success(observation(USD_QUERY, orderRow(1), "")));
        assertThat(observations.observe(USD_QUERY).rejections()).containsExactly(Rejection.APPROVALS_MISMATCH);

        // 결제 목록에 승인이 나타난 새 관측은 앞선 보류와 관계없이 다시 판정한다.
        respondApprovals(200, success(approvals(USD_QUERY, approvalRows(1, 1))));
        respondCohort(200, success(observation(USD_QUERY, orderRow(1), appliedDecisions(List.of(reference(1, 1001))))));
        assertComplete(USD_QUERY);
        assertCompositionCalls(6, 3);
    }

    @Test
    @DisplayName("누락된 주문 판정·위조된 APPLIED·원천 장애를 유효한 미관측과 구분한다")
    void rejectsMissingOrFalseEvidenceWithoutFallback() {
        var expected = reference(1, 1001);
        respondApprovals(200, success(approvals(USD_QUERY, approvalRows(1, 1))));
        respondCohort(200, success(observation(USD_QUERY, "", noEvidence(expected, "UNOBSERVED"))));
        assertThat(observations.observe(USD_QUERY).rejections()).containsExactly(Rejection.APPROVALS_UNOBSERVED);

        respondCohort(200, success(observation(USD_QUERY, "", "")));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondCohort(200, success(observation(USD_QUERY, "", appliedDecisions(List.of(expected)))));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondCohort(500, orderError("false", "ORDER_067"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondCohort(503, orderError("false", "ORDER_068"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.UNAVAILABLE);
        // 주문 관측을 얻지 못하면 결제를 다시 읽지 않는다.
        assertCompositionCalls(6, 5);
    }

    @Test
    @DisplayName("기간·상한 오류와 1,000건 뒤에 남은 승인을 부분 결과나 0으로 치환하지 않는다")
    void classifiesOutOfBoundsWithoutFallback() {
        respondApprovals(400, orderError("false", "PAYMENT_131"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.OUT_OF_BOUNDS);
        assertThat(circuits.circuitBreaker("payment-service").getMetrics().getNumberOfBufferedCalls()).isZero();
        // 1,001번째가 있다는 커서만 보고 멈춘다. 다음 페이지는 읽지 않는다.
        respondApprovalPage(null, 200, approvals(USD_QUERY, approvalRows(1, 500), approvalCursor(1500, AT)));
        respondApprovalPage("1500", 200, approvals(USD_QUERY, approvalRows(501, 500), approvalCursor(2000, AT)));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.OUT_OF_BOUNDS);
        assertCompositionCalls(3, 0);

        respondApprovals(200, success(approvals(USD_QUERY, "")));
        respondCohort(400, orderError("false", "ORDER_066"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.OUT_OF_BOUNDS);
        assertThat(circuits.circuitBreaker("order-service").getMetrics().getNumberOfBufferedCalls()).isZero();
        respondCohort(200, success(observation(USD_QUERY, orderRows(1, 1001), "")));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.OUT_OF_BOUNDS);
        assertCompositionCalls(5, 2);
    }

    @Test
    @DisplayName("결제 봉투의 범위, 통화, 관측 시각, 순서와 식별자 위반에서 주문을 조회하지 않는다")
    void rejectsInvalidPaymentObservationBeforeFetchingOrders() {
        String valid = approvals(USD_QUERY, approvalRows(1, 1));
        List<String> invalidBodies = List.of(
            valid.replace(FROM.toString(), FROM.minusNanos(1000).toString()),
            valid.replace("\"currency\":\"USD\",\"observedAt\"", "\"currency\":null,\"observedAt\""),
            valid.replace("\"currency\":\"USD\",\"observedAt\"", "\"observedAt\""),
            valid.replace(TO.plusNanos(1).toString(), FROM.toString()),
            valid.replace(AT.toString(), TO.toString()),
            valid.replace(AT.toString(), AT.plusNanos(1).toString()),
            valid.replace("\"1001\"", "\"01001\""),
            valid.replace("\"1001\"", "1001"),
            valid.replace("\"references\":[", "\"references\":[],\"references\":["),
            valid.replace("\"references\"", "\"unknown\""),
            approvals(USD_QUERY, approvalRow(2) + "," + approvalRow(1)),
            approvals(USD_QUERY, approvalRow(1) + "," + approvalRow(2).replace("\"orderId\":\"2\"", "\"orderId\":\"1\"")),
            valid.replace(",\"next\":null", ""),
            approvals(USD_QUERY, approvalRow(1), approvalCursor(1001, AT)),
            approvals(USD_QUERY, "", approvalCursor(1001, AT)),
            approvals(USD_QUERY, approvalRows(1, 500), approvalCursor(1499, AT)),
            approvals(USD_QUERY, approvalRows(1, 500), approvalCursor(1500, AT.plusNanos(1000))),
            approvals(USD_QUERY, approvalRows(1, 500), "{}"),
            approvals(USD_QUERY, approvalRows(1, 501))
        );
        for (String body : invalidBodies) {
            respondApprovals(200, success(body));
            assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        }
        respondApprovals(200, success(valid) + " {}");
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        assertCompositionCalls(invalidBodies.size() + 1, 0);
    }

    @Test
    @DisplayName("결제 다음 페이지의 범위 변경, 순서 역행과 앞 페이지에 있던 식별자를 거절하고 조회 장애와 구분한다")
    void rejectsInvalidPaymentContinuationBeforeFetchingOrders() {
        String next = approvals(USD_QUERY, approvalRow(501));
        List<String> invalidBodies = List.of(
            next.replace(FROM.toString(), FROM.minusNanos(1000).toString()),
            next.replace(",\"next\":null", ""),
            approvals(USD_QUERY, approvalRow(500)),
            approvals(USD_QUERY, approvalRow(501).replace(AT.toString(), AT.minusNanos(1000).toString())),
            approvals(USD_QUERY, approvalRow(501).replace("\"orderId\":\"501\"", "\"orderId\":\"1\"")),
            approvals(USD_QUERY, approvalRow(1).replace(AT.toString(), AT.plusNanos(1000).toString()))
        );
        respondApprovalPage(null, 200, approvals(USD_QUERY, approvalRows(1, 500), approvalCursor(1500, AT)));
        for (String body : invalidBodies) {
            respondApprovalPage("1500", 200, body);
            assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        }
        respondApprovalPage("1500", 503, "null");
        assertFailure(() -> observations.observe(USD_QUERY), Kind.UNAVAILABLE);
        assertCompositionCalls(2 * (invalidBodies.size() + 1), 0);
    }

    @Test
    @DisplayName("부분 응답과 성공·오류가 모순된 HTTP 봉투는 원천 계약 위반으로 거절한다")
    void rejectsPartialAndContradictoryHttpResponses() {
        String payment = success(approvals(USD_QUERY, ""));
        respondApprovals(206, payment);
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondApprovals(200, payment.replace("\"success\":true", "\"success\":true,\"resultCode\":\"PAYMENT_023\""));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        assertCompositionCalls(2, 0);

        respondApprovals(200, payment);
        respondCohort(206, success(observation(USD_QUERY, "", "")));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        assertCompositionCalls(3, 1);
    }

    @Test
    @DisplayName("권한·범위 코드와 상태가 모순된 결제 응답 및 조회 장애를 구분한다")
    void classifiesPaymentFailuresWithoutFallback() {
        respondApprovals(403, orderError("false", "SYNTHETIC_FORBIDDEN"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondApprovals(400, orderError("false", "PAYMENT_136"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondApprovals(409, orderError("false", "PAYMENT_131"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondApprovals(400, orderError("true", "PAYMENT_131"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondApprovals(400, orderError("false", "PAYMENT_131").replace("\"dataBody\":null", "\"dataBody\":{}"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondApprovals(500, orderError("false", "PAYMENT_023"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.REJECTED);
        respondApprovals(503, orderError("false", "PAYMENT_024"));
        assertFailure(() -> observations.observe(USD_QUERY), Kind.UNAVAILABLE);
        assertCompositionCalls(7, 0);
    }

    private void assertComplete(Query query) {
        var comparison = observations.observe(query);
        assertThat(comparison.rejections()).isEmpty();
        assertThat(comparison.isComplete()).isTrue();
    }

    private static String appliedDecisions(List<Reference> references) {
        return references.stream().map(ref -> decision(ref, "APPLIED", "\"" + (5000 + ref.paymentId()) + "\"", "\"PAID\"", false, "null"))
            .collect(Collectors.joining(","));
    }

    private static void assertCompositionCalls(int paymentGets, int orderPosts) {
        SERVER.verify(paymentGets, getRequestedFor(urlPathEqualTo(APPROVAL_PATH)));
        SERVER.verify(orderPosts, postRequestedFor(urlEqualTo(OBSERVATION_PATH)));
        SERVER.verify(0, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
        assertNoCostsOrFees();
    }

    private static void respondApprovals(int status, String body) {
        SERVER.stubFor(get(urlPathEqualTo(APPROVAL_PATH)).willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json")
            .withBody(body)));
    }

    /** 결제 승인의 한 페이지. {@code afterPaymentId}가 null이면 커서 없는 첫 페이지다. */
    private static void respondApprovalPage(String afterPaymentId, int status, String body) {
        SERVER.stubFor(get(urlPathEqualTo(APPROVAL_PATH)).withQueryParam("afterPaymentId", afterPaymentId == null ? absent() : equalTo(afterPaymentId))
            .willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(success(body))));
    }

    private static String approvals(Query query, String references) {
        return approvals(query, references, "null");
    }

    private static String approvals(Query query, String references, String next) {
        String currency = query.currency() == null ? "null" : "\"" + query.currency().name() + "\"";
        return """
            {"from":"%s","to":"%s","currency":%s,"observedAt":"%s","references":[%s],"next":%s}
            """.formatted(query.from(), query.to(), currency, query.to().plusNanos(1), references, next);
    }

    private static String approvalCursor(long paymentId, Instant approvedAt) {
        return "{\"approvedAt\":\"%s\",\"paymentId\":\"%d\"}".formatted(approvedAt, paymentId);
    }

    private static String approvalRows(long firstId, int size) {
        return LongStream.range(firstId, firstId + size).mapToObj(ContributionMarginSourceClientAdapterTest::approvalRow).collect(Collectors.joining(","));
    }

    private static String approvalRow(long id) {
        return """
            {"orderId":"%d","paymentId":"%d","approvedAt":"%s","currency":"USD"}
            """.formatted(id, id + 1000, AT);
    }

    @Test
    @DisplayName("단일 주문 관측이 64비트 ID와 USD 최소 단위, 승인별 관측 상태를 보존한다")
    void readsFixedOrderObservationWithSignedRequest() {
        long orderId = 9_007_199_254_740_993L;
        var applied = reference(orderId, Long.MAX_VALUE);
        var rejected = reference(9003, 9010);
        var alreadyPaid = reference(orderId, 9011);
        var mismatch = reference(9001, 1002);
        var missing = reference(9002, 9012);
        var expected = List.of(applied, rejected, alreadyPaid, mismatch, missing);
        String order = orderRow(1).replace("\"orderId\":\"1\"", "\"orderId\":\"" + orderId + "\"")
            .replace("\"paymentId\":\"1001\"", "\"paymentId\":\"" + Long.MAX_VALUE + "\"")
            .replace("\"refunds\":[]", """
                "refunds":[{"claimId":"9007199254740997","kind":"RETURN","recordedRefund":{"amount":250,"currency":"USD"},
                "returnDeduction":{"amount":0,"currency":"USD"},"restockState":"UNKNOWN",
                "lines":[{"lineId":"2001","quantity":1,"restockedQuantity":null}]}]
                """);
        String decisions = String.join(",",
            decision(applied, "APPLIED", "\"9007199254740995\"", "\"PAID\"", false, "null"),
            decision(rejected, "REJECTION_RECORDED", "\"9007199254740996\"", "\"REJECTED_ORDER_CANCELED\"", true, "\"" + TO.plusSeconds(1) + "\""),
            decision(alreadyPaid, "REJECTION_RECORDED", "\"9004\"", "\"REJECTED_ALREADY_PAID\"", false, "null"),
            noEvidence(mismatch, "REFERENCE_MISMATCH"), noEvidence(missing, "UNOBSERVED"));
        respondCohort(200, success(observation(USD_QUERY, order + "," + orderRow(2), decisions)));

        var result = orderCohort.observe(USD_QUERY, expected);

        assertThat(result.query()).isEqualTo(USD_QUERY);
        assertThat(result.readStartedAt()).isEqualTo(TO.plusNanos(1));
        assertThat(result.paidOrders()).extracting(row -> row.orderId()).containsExactly(orderId, 2L);
        assertThat(result.paidOrders().getFirst().paymentId()).isEqualTo(Long.MAX_VALUE);
        assertThat(result.paidOrders().getFirst().itemsAmount()).isEqualTo(Money.of(1000, CurrencyCode.USD));
        assertThat(result.paidOrders().getFirst().lines().getFirst().sale().unitPrice()).isEqualTo(Money.of(250, CurrencyCode.USD));
        var refund = result.paidOrders().getFirst().refunds().getFirst();
        assertThat(refund.claimId()).isEqualTo(9_007_199_254_740_997L);
        assertThat(refund.returnDeduction()).isEqualTo(Money.zero(CurrencyCode.USD));
        assertThat(refund.restockState().name()).isEqualTo("UNKNOWN");
        assertThat(refund.lines().getFirst().restockedQuantity()).isNull();
        assertThat(result.expectedDecisions()).extracting(Decision::status)
            .containsExactly(Status.APPLIED, Status.REJECTION_RECORDED, Status.REJECTION_RECORDED, Status.REFERENCE_MISMATCH, Status.UNOBSERVED);
        assertThat(result.expectedDecisions().get(1)).isEqualTo(new Decision(rejected, Status.REJECTION_RECORDED, 9_007_199_254_740_996L,
            RecordedResult.REJECTED_ORDER_CANCELED, true, TO.plusSeconds(1)));
        assertThat(result.expectedDecisions().get(2).recordedResult()).isEqualTo(RecordedResult.REJECTED_ALREADY_PAID);
        assertThat(result.expectedDecisions().getLast()).isEqualTo(new Decision(missing, Status.UNOBSERVED, null, null, false, null));
        var requests = SERVER.findAll(postRequestedFor(urlEqualTo(OBSERVATION_PATH)).withRequestBody(equalToJson("""
            {"from":"%s","to":"%s","currency":"USD","expectedApprovals":[%s]}
            """.formatted(FROM, TO, expected.stream().map(ContributionMarginSourceClientAdapterTest::wireReference).collect(Collectors.joining(","))))));
        assertThat(requests).singleElement().satisfies(request -> assertToken(request.getHeader("Authorization"), "order-service"));
        assertOnlyCohortPosts(1);
    }

    @Test
    @DisplayName("빈 관측과 요청에 없던 PAID 주문을 각각 보존한다")
    void preservesEmptyObservationAndUnexpectedOrders() {
        var all = new Query(FROM, TO, null);
        respondCohort(200, success(observation(all, "", "")));
        var empty = orderCohort.observe(all, List.of());
        assertThat(empty.paidOrders()).isEmpty();
        assertThat(empty.expectedDecisions()).isEmpty();

        respondCohort(200, success(observation(all, orderRow(1), "")));
        var unexpected = orderCohort.observe(all, List.of());
        assertThat(unexpected.paidOrders()).hasSize(1);
        assertThat(unexpected.expectedDecisions()).isEmpty();
        assertOnlyCohortPosts(2);
    }

    @Test
    @DisplayName("1,000건까지 한 요청으로 받고 요청 또는 응답 1,001건은 잘라 쓰지 않는다")
    void enforcesReferenceAndOrderBudgets() {
        var expected = LongStream.rangeClosed(1, 1000).mapToObj(row -> reference(row, row + 1000)).toList();
        String decisions = expected.stream().map(ref -> decision(ref, "APPLIED", "\"" + (5000 + ref.paymentId()) + "\"", "\"PAID\"", false, "null"))
            .collect(Collectors.joining(","));
        respondCohort(200, success(observation(USD_QUERY, orderRows(1, 1000), decisions)));
        assertThat(orderCohort.observe(USD_QUERY, expected).paidOrders()).hasSize(1000);

        var tooMany = LongStream.rangeClosed(1, 1001).mapToObj(row -> reference(row, row + 1000)).toList();
        assertFailure(() -> orderCohort.observe(USD_QUERY, tooMany), Kind.OUT_OF_BOUNDS);
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of(expected.getFirst(), expected.getFirst())), Kind.REJECTED);
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of(new Reference(1, 2, TO, CurrencyCode.USD))), Kind.REJECTED);
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of(new Reference(1, 2, AT, CurrencyCode.KRW))), Kind.REJECTED);
        respondCohort(200, success(observation(USD_QUERY, orderRows(1, 1001), decisions)));
        assertFailure(() -> orderCohort.observe(USD_QUERY, expected), Kind.OUT_OF_BOUNDS);
        respondCohort(200, success(observation(USD_QUERY, orderRows(1, 1000), decisions + "," + noEvidence(tooMany.getLast(), "UNOBSERVED"))));
        assertFailure(() -> orderCohort.observe(USD_QUERY, expected), Kind.OUT_OF_BOUNDS);
        assertOnlyCohortPosts(3);
    }

    @Test
    @DisplayName("모순된 판정, 누락·치환·재정렬된 참조를 원천 위반으로 거절한다")
    void rejectsInvalidDecisionEvidence() {
        var applied = reference(1, 1001);
        var other = reference(1, 9000);
        var expected = List.of(applied, other);
        String first = decision(applied, "APPLIED", "\"3001\"", "\"PAID\"", false, "null");
        String last = noEvidence(other, "UNOBSERVED");
        var invalid = List.of(
            first.replace("\"3001\"", "3001") + "," + last,
            first.replace("\"PAID\"", "\"REJECTED_ALREADY_PAID\"") + "," + last,
            first.replace("\"APPLIED\"", "\"UNOBSERVED\"") + "," + last,
            noEvidence(applied, "REFERENCE_MISMATCH") + "," + last,
            noEvidence(applied, "UNOBSERVED") + "," + last,
            decision(applied, "REJECTION_RECORDED", "\"3001\"", "\"REJECTED_ORDER_CANCELED\"", false, "null") + "," + last,
            first + "," + decision(other, "APPLIED", "\"3002\"", "\"PAID\"", false, "null"),
            first + "," + decision(other, "REJECTION_RECORDED", "\"3001\"", "\"REJECTED_ALREADY_PAID\"", false, "null"),
            first + "," + decision(other, "REJECTION_RECORDED", "\"3002\"", "\"REJECTED_ALREADY_PAID\"", true, "null"),
            first + "," + decision(other, "REJECTION_RECORDED", "\"3002\"", "\"REJECTED_ORDER_CANCELED\"", false, "\"" + TO + "\""),
            first + "," + decision(other, "UNOBSERVED", "null", "null", true, "null"),
            first + "," + decision(other, "REFERENCE_MISMATCH", "\"3002\"", "null", false, "null"),
            first + "," + last.replace("\"orderPaymentId\":null,", ""),
            first + "," + noEvidence(reference(2, 9000), "UNOBSERVED"),
            last + "," + first, first
        );
        for (String decisions : invalid) {
            respondCohort(200, success(observation(USD_QUERY, orderRow(1), decisions)));
            assertFailure(() -> orderCohort.observe(USD_QUERY, expected), Kind.REJECTED);
        }
        respondCohort(200, success(observation(USD_QUERY, "", first + "," + last)));
        assertFailure(() -> orderCohort.observe(USD_QUERY, expected), Kind.REJECTED);
        assertOnlyCohortPosts(invalid.size() + 1);
    }

    @Test
    @DisplayName("응답 범위·봉투·PAID 고유 키와 Money의 정수 범위·통화를 검증한다")
    void rejectsMalformedScopeAndMoney() {
        String order = orderRow(1);
        String valid = observation(USD_QUERY, order, "");
        String zeroPaid = order.replace("\"amount\":1000", "\"amount\":0").replace("\"amount\":100", "\"amount\":0")
            .replace("\"amount\":1100", "\"amount\":0").replace("\"amount\":250", "\"amount\":0");
        String refunded = valid.replace("\"refunds\":[]", """
            "refunds":[{"claimId":"3001","kind":"RETURN","recordedRefund":{"amount":250,"currency":"USD"},
            "returnDeduction":{"amount":0,"currency":"USD"},"restockState":"UNKNOWN",
            "lines":[{"lineId":"2001","quantity":1,"restockedQuantity":null}]}]
            """);
        var invalid = List.of(
            observation(USD_QUERY, zeroPaid, ""),
            valid.replace("\"totalAmount\":{\"amount\":1100", "\"totalAmount\":{\"amount\":1099"),
            valid.replace("\"lineAmount\":{\"amount\":1000", "\"lineAmount\":{\"amount\":999"),
            refunded.replace("\"quantity\":1,\"restockedQuantity\"", "\"quantity\":0,\"restockedQuantity\""),
            refunded.replace("\"quantity\":1,\"restockedQuantity\"", "\"quantity\":5,\"restockedQuantity\""),
            refunded.replace("\"restockedQuantity\":null", "\"restockedQuantity\":1"),
            refunded.replace("\"lineId\":\"2001\",\"quantity\":1", "\"lineId\":\"2010\",\"quantity\":1"),
            refunded.replace("\"recordedRefund\":{\"amount\":250", "\"recordedRefund\":{\"amount\":1101"),
            valid.replace(FROM.toString(), AT.toString()),
            valid.replace(TO.plusNanos(1).toString(), AT.toString()),
            valid.replace("\"currency\":\"USD\",\"readStartedAt\"", "\"currency\":null,\"readStartedAt\""),
            valid.replace("\"paidOrders\":[", "\"paidOrders\":[],\"paidOrders\":["),
            valid.replace("\"expectedDecisions\":[]", "\"expectedDecisions\":null"),
            valid.replace("\"amount\":250", "\"amount\":250.0"),
            valid.replace("\"amount\":250", "\"amount\":\"250\""),
            valid.replace("\"amount\":250", "\"amount\":9223372036854775808"),
            valid.replace("\"unitPrice\":{\"amount\":250,\"currency\":\"USD\"}", "\"unitPrice\":{\"amount\":250,\"currency\":\"KRW\"}"),
            valid.replace("\"paymentId\":\"1001\"", "\"paymentId\":\"01001\""),
            valid.replace(AT.toString(), TO.toString()),
            observation(USD_QUERY, order + "," + orderRow(2).replace("\"paymentId\":\"1002\"", "\"paymentId\":\"1001\""), ""),
            observation(USD_QUERY, order + "," + orderRow(2).replace("\"orderId\":\"2\"", "\"orderId\":\"1\""), "")
        );
        for (String body : invalid) {
            respondCohort(200, success(body));
            assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.REJECTED);
        }
        respondCohort(200, success(valid) + " {}");
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.REJECTED);
        respondCohort(206, success(valid));
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.REJECTED);
        assertOnlyCohortPosts(invalid.size() + 2);
    }

    @Test
    @DisplayName("정형 모순과 권한 오류를 저장소·전송 장애 및 열린 회로와 구분한다")
    void rejectsAndClassifiesFailuresWithoutFallback() {
        respondCohort(400, orderError("false", "ORDER_066"));
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.OUT_OF_BOUNDS);
        respondCohort(403, orderError("false", "SECURITY_005"));
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.REJECTED);
        respondCohort(500, orderError("false", "ORDER_067"));
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.REJECTED);
        respondCohort(500, orderError("false", "SYNTHETIC_OTHER_ERROR"));
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.UNAVAILABLE);
        respondCohort(503, orderError("false", "ORDER_068"));
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.UNAVAILABLE);
        SERVER.verify(5, postRequestedFor(urlEqualTo(OBSERVATION_PATH)));
        SERVER.stubFor(post(urlEqualTo(OBSERVATION_PATH)).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.UNAVAILABLE);
        int postsAfterReset = SERVER.findAll(postRequestedFor(urlEqualTo(OBSERVATION_PATH))).size();
        assertThat(postsAfterReset).isBetween(6, 7);
        circuits.circuitBreaker("order-service").transitionToForcedOpenState();
        assertFailure(() -> orderCohort.observe(USD_QUERY, List.of()), Kind.UNAVAILABLE);
        assertOnlyCohortPosts(postsAfterReset);
    }

    private static void assertOnlyCohortPosts(int count) {
        SERVER.verify(count, postRequestedFor(urlEqualTo(OBSERVATION_PATH)));
        SERVER.verify(0, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
        SERVER.verify(0, getRequestedFor(urlPathEqualTo(APPROVAL_PATH)));
        assertNoCostsOrFees();
    }

    private static void respondCohort(int status, String body) {
        SERVER.stubFor(post(urlEqualTo(OBSERVATION_PATH)).willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json")
            .withBody(body)));
    }

    private static String observation(Query query, String paid, String decisions) {
        String currency = query.currency() == null ? "null" : "\"" + query.currency().name() + "\"";
        return """
            {"from":"%s","to":"%s","currency":%s,"readStartedAt":"%s","paidOrders":[%s],"expectedDecisions":[%s]}
            """.formatted(query.from(), query.to(), currency, query.to().plusNanos(1), paid, decisions);
    }

    private static Reference reference(long orderId, long paymentId) {
        return new Reference(orderId, paymentId, AT, CurrencyCode.USD);
    }

    private static String wireReference(Reference reference) {
        return """
            {"orderId":"%d","paymentId":"%d","approvedAt":"%s","currency":"%s"}
            """.formatted(reference.orderId(), reference.paymentId(), reference.approvedAt(), reference.currency());
    }

    private static String noEvidence(Reference reference, String status) {
        return decision(reference, status, "null", "null", false, "null");
    }

    private static String decision(Reference reference, String status, String rowId, String result, boolean claim, String restoredAt) {
        return """
            {"reference":%s,"status":"%s","orderPaymentId":%s,"recordedResult":%s,"reservationRestorationClaimRecorded":%s,"reservationRestoredAt":%s}
            """.formatted(wireReference(reference), status, rowId, result, claim, restoredAt);
    }

    private static String orderError(String success, String code) {
        return """
            {"dataHeader":{"success":%s,"resultCode":"%s","resultMessage":"SYNTHETIC_PRIVATE_BODY"},"dataBody":null}
            """.formatted(success, code);
    }

    private static void assertNoCostsOrFees() {
        SERVER.verify(0, postRequestedFor(urlPathEqualTo(COST_PATH)));
        SERVER.verify(0, getRequestedFor(urlPathEqualTo(FEE_PATH)));
    }

    private static MappingBuilder orderRequest(String afterId) {
        return get(urlPathEqualTo(ORDER_PATH)).withQueryParam("afterApprovalId", afterId == null ? absent() : equalTo(afterId));
    }

    private static void respondOrders(String afterId, String body) {
        SERVER.stubFor(orderRequest(afterId).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(success(body))));
    }

    private static void respondOrderCosts(CurrencyCode currency) {
        SERVER.stubFor(post(urlPathEqualTo(COST_PATH)).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(success("""
            {"items":[{"skuId":"101","at":"2026-12-01T00:00:00.123456Z","costs":[
            {"costType":{"code":"GOODS"},"amount":{"amount":70,"currency":"%s"},"effectiveFrom":"2026-12-01T00:00:00Z","recordedAt":"2026-12-01T00:01:00Z"},
            {"costType":{"code":"PACKAGING"},"amount":{"amount":10,"currency":"%s"},"effectiveFrom":"2026-12-01T00:00:00Z","recordedAt":"2026-12-01T00:01:00Z"}
            ]}]}
            """.formatted(currency, currency)))));
    }

    private static String krwRows(long firstId) {
        return orderRows(firstId, 50).replace("\"USD\"", "\"KRW\"");
    }

    private static String page(String rows, String next) {
        return "{\"orders\":[" + rows + "],\"next\":" + next + "}";
    }

    private static String cursor(long approvalId, Instant approvedAt) {
        return "{\"approvedAt\":\"%s\",\"approvalId\":\"%d\"}".formatted(approvedAt, approvalId);
    }

    private static String orderRows(long firstId, int size) {
        return LongStream.range(firstId, firstId + size).mapToObj(ContributionMarginSourceClientAdapterTest::orderRow).collect(Collectors.joining(","));
    }

    private static String orderRow(long id) {
        return """
            {"orderId":"%d","paymentId":"%d","approvedAt":"%s","currency":"USD","itemsAmount":{"amount":1000,"currency":"USD"},
            "shippingFee":{"amount":100,"currency":"USD"},"totalAmount":{"amount":1100,"currency":"USD"},
            "lines":[{"lineId":"%d","productId":"201","skuId":"101","quantity":4,"unitPrice":{"amount":250,"currency":"USD"},
            "lineAmount":{"amount":1000,"currency":"USD"}}],"refunds":[]}
            """.formatted(id, id + 1000, AT, id + 2000);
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
