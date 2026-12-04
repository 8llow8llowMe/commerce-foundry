package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.feign.ReorderExplanationSnapshotClient;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Uncertainty;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort.State;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationJobProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 실제 Operations Feign과 서비스 토큰을 loopback Product 응답으로 검증한다. */
@SpringBootTest(properties = {"operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:reorder-explanation-adapter;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "spring.cloud.openfeign.client.config.reorderExplanationSnapshotClient.read-timeout=1000"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReorderExplanationSnapshotClientAdapterTest {

    private static final long SKU_ID = 9_007_199_254_740_993L;
    private static final String CALCULATED_AT = "2026-11-18T03:04:05.123456Z";
    private static final Key KEY = new Key(SKU_ID, Instant.parse(CALCULATED_AT), "recipe-v1");
    private static final String PATH = "/internal/v1/stocks/reorder-suggestions/" + SKU_ID + "/explanation-input";
    private static final String SENTINEL = "SENTINEL_PRODUCT_BODY";
    private static final WireMockServer SERVER = start();

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private ReorderExplanationSnapshotClient client;

    private ReorderExplanationSnapshotClientAdapter adapter;

    private static WireMockServer start() {
        var server = new WireMockServer(wireMockConfig().bindAddress("127.0.0.1").dynamicPort());
        server.start();
        return server;
    }

    @DynamicPropertySource
    static void url(DynamicPropertyRegistry properties) {
        properties.add("spring.cloud.openfeign.client.config.reorderExplanationSnapshotClient.url", SERVER::baseUrl);
    }

    @BeforeAll
    void feignProxyAloneDoesNotConnectHandlerOrReachProduct() {
        assertThat(client).isNotNull();
        assertThat(applicationContext.getBeansOfType(ReorderExplanationSnapshotPort.class)).isEmpty();
        assertThat(applicationContext.getBeansOfType(ReorderExplanationJobProcessor.class)).isEmpty();
        assertThat(SERVER.getAllServeEvents()).isEmpty();
        adapter = new ReorderExplanationSnapshotClientAdapter(client);
    }

    @BeforeEach
    void reset() {
        SERVER.resetAll();
    }

    @AfterAll
    static void stop() {
        SERVER.stop();
    }

    @Test
    void checksExactIdentityWithAServiceJwtAndNoRecipeOnTheWire() {
        json(200, success("\"" + SKU_ID + "\"", CALCULATED_AT));

        assertThat(adapter.check(KEY)).isEqualTo(State.CURRENT);

        var requests = SERVER.findAll(getRequestedFor(urlPathEqualTo(PATH)));
        assertThat(requests).hasSize(1);
        var request = requests.getFirst();
        assertThat(request.getUrl()).doesNotContain("&", "recipe");
        assertThat(request.queryParameter("calculatedAt").values()).containsExactly(CALCULATED_AT);
        assertThat(request.getHeaders().getHeader("Authorization").values()).hasSize(1);
        String authorization = request.getHeader("Authorization");
        assertThat(authorization).startsWith("Bearer ");
        var jwt = InternalTokenDecoderFactory.create(TestServiceTokens.properties("product-service"), Clock.systemUTC())
            .decode(authorization.substring("Bearer ".length()));
        assertThat(jwt.getAudience()).containsExactly("product-service");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("operations-service");
    }

    @Test
    void acceptsOmittedSuccessCode() {
        json(200, success("\"" + SKU_ID + "\"", CALCULATED_AT).replace(",\"resultCode\":null", ""));

        assertThat(adapter.check(KEY)).isEqualTo(State.CURRENT);
    }

    @Test
    void loadsOnlyApprovedSnapshotFactsForRegistration() {
        String body = registrationBody();
        json(200, body);

        assertThat(adapter.load(KEY)).isEqualTo(new Facts(SENTINEL, 28, 21, 10, 6, 3, 4, null, 2L, List.of(Uncertainty.SHORT_HISTORY)));

        json(200, body.replace("\"availableQuantity\":4", "\"availableQuantity\":\"4\""));
        assertLoadError(ReorderExplanationErrorCode.UNAVAILABLE);
    }

    @ParameterizedTest
    @CsvSource({
        "404, STOCK_REORDER_004, SNAPSHOT_NOT_FOUND",
        "409, STOCK_REORDER_005, SNAPSHOT_STALE",
        "409, STOCK_REORDER_004, UNAVAILABLE",
        "503, STOCK_REORDER_005, UNAVAILABLE"
    })
    void registrationPreservesOnlyTheRecognizedSnapshotErrors(int status, String code, ReorderExplanationErrorCode expected) {
        json(status, error(code));

        assertLoadError(expected);
    }

    @ParameterizedTest
    @CsvSource({
        "404, STOCK_REORDER_004, STALE",
        "409, STOCK_REORDER_005, STALE",
        "404, STOCK_REORDER_005, UNAVAILABLE",
        "409, STOCK_REORDER_004, UNAVAILABLE",
        "404, OTHER, UNAVAILABLE",
        "400, STOCK_REORDER_004, UNAVAILABLE",
        "401, STOCK_REORDER_004, UNAVAILABLE",
        "403, STOCK_REORDER_005, UNAVAILABLE",
        "429, STOCK_REORDER_004, UNAVAILABLE",
        "503, STOCK_REORDER_005, UNAVAILABLE"
    })
    void onlyPairedProductFailureStatusAndCodeAreStale(int status, String code, State expected) {
        json(status, error(code));

        assertThat(adapter.check(KEY)).isEqualTo(expected);
    }

    @Test
    void proxyFailureOrBogusSuccessEnvelopeDoesNotBecomeStale(CapturedOutput output) {
        json(404, "proxy failure " + SENTINEL);
        assertThat(adapter.check(KEY)).isEqualTo(State.UNAVAILABLE);
        json(409, error("STOCK_REORDER_005").replace("\"success\":false", "\"success\":true"));
        assertThat(adapter.check(KEY)).isEqualTo(State.UNAVAILABLE);
        assertThat(output).doesNotContain(SENTINEL);
    }

    @ParameterizedTest
    @MethodSource("invalidCurrentBodies")
    void rejectsMalformedOrMismatchedSuccessBody(String body) {
        json(200, body);

        assertThat(adapter.check(KEY)).isEqualTo(State.UNAVAILABLE);
    }

    private static Stream<String> invalidCurrentBodies() {
        String valid = success("\"" + SKU_ID + "\"", CALCULATED_AT);
        return Stream.of(
            success(Long.toString(SKU_ID), CALCULATED_AT),
            success("\"0" + SKU_ID + "\"", CALCULATED_AT),
            success("\"" + (SKU_ID + 1) + "\"", CALCULATED_AT),
            success("\"" + SKU_ID + "\"", "2026-11-18T03:04:05.123457Z"),
            success("\"" + SKU_ID + "\"", "invalid timestamp"),
            valid.replace("\"success\":true", "\"success\":\"true\""),
            valid.replace("\"resultCode\":null", "\"resultCode\":\"STOCK_REORDER_004\""),
            valid.replace("\"skuId\":", "\"skuId\":\"wrong\",\"skuId\":"),
            valid + "{}",
            "{\"dataHeader\":{\"success\":true}}",
            "{\"dataBody\":{\"skuId\":\"" + SKU_ID + "\",\"calculatedAt\":\"" + CALCULATED_AT + "\"}}",
            ""
        );
    }

    @Test
    void matchingBodyWithDifferentHttpStatusIsUnavailable() {
        json(201, success("\"" + SKU_ID + "\"", CALCULATED_AT));

        assertThat(adapter.check(KEY)).isEqualTo(State.UNAVAILABLE);
    }

    @Test
    void refusesRedirectBeforeAnotherEndpointCanBeRead() {
        String redirectedPath = "/unexpected-snapshot";
        SERVER.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse()
            .withStatus(302)
            .withHeader("Location", SERVER.baseUrl() + redirectedPath)));
        SERVER.stubFor(get(urlPathEqualTo(redirectedPath)).willReturn(aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody(success("\"" + SKU_ID + "\"", CALCULATED_AT))));

        assertThat(adapter.check(KEY)).isEqualTo(State.UNAVAILABLE);
        assertThat(SERVER.findAll(getRequestedFor(urlPathEqualTo(redirectedPath)))).isEmpty();
    }

    @Test
    void rejectsOversizeBodies() {
        json(200, success("\"" + SKU_ID + "\"", CALCULATED_AT).replace(SENTINEL, "x".repeat(20 * 1024)));

        assertThat(adapter.check(KEY)).isEqualTo(State.UNAVAILABLE);
    }

    @Test
    void readTimeoutIsUnavailable() {
        SERVER.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse()
            .withStatus(200)
            .withFixedDelay(3000)
            .withHeader("Content-Type", "application/json")
            .withBody(success("\"" + SKU_ID + "\"", CALCULATED_AT))));

        assertThat(adapter.check(KEY)).isEqualTo(State.UNAVAILABLE);
    }

    private static void json(int status, String body) {
        SERVER.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static String success(String sku, String calculatedAt) {
        return """
            {"dataHeader":{"success":true,"resultCode":null},"dataBody":{"skuId":%s,"calculatedAt":"%s","productName":"%s","recommendedQuantity":25}}
            """.formatted(sku, calculatedAt, SENTINEL);
    }

    private static String registrationBody() {
        return """
            {"dataHeader":{"success":true},"dataBody":{"skuId":"%d","calculatedAt":"%s","productName":"%s",
             "salesWindowDays":28,"effectiveDays":21,"netSoldQuantity":10,"recentSoldQuantity":6,"previousSoldQuantity":3,"availableQuantity":4,
             "leadTimeDays":null,"incomingQuantity":2,"uncertainties":["SHORT_HISTORY"],"recommendedQuantity":25,"daysOfCover":3}}
            """.formatted(SKU_ID, CALCULATED_AT, SENTINEL);
    }

    private void assertLoadError(ReorderExplanationErrorCode expected) {
        assertThatThrownBy(() -> adapter.load(KEY)).isInstanceOfSatisfying(ReorderExplanationException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(expected);
            assertThat(failure.getMessage()).doesNotContain(SENTINEL);
            assertThat(failure.getCause()).isNull();
        });
    }

    private static String error(String code) {
        return """
            {"dataHeader":{"success":false,"resultCode":"%s","resultMessage":"%s"},"dataBody":null}
            """.formatted(code, SENTINEL);
    }
}
