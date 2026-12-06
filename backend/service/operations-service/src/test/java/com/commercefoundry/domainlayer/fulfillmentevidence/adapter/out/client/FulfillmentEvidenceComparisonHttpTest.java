package com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException.Reason;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException.Source;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.Candidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.ShipmentStatus;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.in.FulfillmentEvidenceComparisonUseCase;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 두 원천을 합성 HTTP로 대체하고 실제 Feign, 비교 유스케이스와 서비스 토큰을 사용한다. */
@SpringBootTest(properties = {"operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:fulfillment-evidence;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "spring.cloud.openfeign.client.config.fulfillmentShipmentSourceClient.read-timeout=1000"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FulfillmentEvidenceComparisonHttpTest {

    private static final String ORDER_PATH = "/internal/v1/orders/overdue-fulfillment-candidates";
    private static final String SHIPMENT_PATH = "/internal/v1/shipment-observations";
    private static final String ORDER_CIRCUIT = "fulfillment-evidence-order";
    private static final String SHIPMENT_CIRCUIT = "fulfillment-evidence-delivery";
    private static final String FIRST = "9007199254740993";
    private static final String SECOND = "9007199254740994";
    private static final String THIRD = "9007199254740995";
    private static final Instant FROM = Instant.parse("2025-11-01T00:00:00.000001Z");
    private static final Instant CUTOFF = FROM.plus(Duration.ofDays(31));
    private static final Instant STORED_AT = CUTOFF.plusSeconds(1);
    private static final String MARKER = "synthetic-source-error";

    private static final WireMockServer SERVER = startServer();

    @Autowired private FulfillmentEvidenceComparisonUseCase useCase;
    @Autowired private CircuitBreakerRegistry registry;

    private static WireMockServer startServer() {
        var server = new WireMockServer(wireMockConfig().bindAddress("127.0.0.1").dynamicPort());
        server.start();
        return server;
    }

    @DynamicPropertySource
    static void sourceUrls(DynamicPropertyRegistry properties) {
        properties.add("spring.cloud.openfeign.client.config.fulfillmentOrderSourceClient.url", SERVER::baseUrl);
        properties.add("spring.cloud.openfeign.client.config.fulfillmentShipmentSourceClient.url", SERVER::baseUrl);
    }

    @BeforeEach
    void reset() {
        SERVER.resetAll();
        registry.circuitBreaker(ORDER_CIRCUIT).reset();
        registry.circuitBreaker(SHIPMENT_CIRCUIT).reset();
    }

    @AfterAll
    static void stop() {
        SERVER.stop();
    }

    @Test
    void comparesOnlyTheRequestedStringIdsAndRetainsBothKindsOfIncompleteness() {
        reply(ORDER_PATH, 200, orderPage(orderRow(FIRST) + "," + orderRow(SECOND) + "," + orderRow(THIRD), true, true));
        reply(SHIPMENT_PATH, 200, shipmentPage(shipmentRow(SECOND, false) + "," + shipmentRow(THIRD, true)));

        var result = useCase.compare(new FulfillmentEvidenceQuery(FROM, CUTOFF, 3));

        assertThat(result.truncated()).isTrue();
        assertThat(result.missingApprovalEvidence()).isTrue();
        assertThat(result.candidates()).containsExactly(
            new Candidate(FIRST, FROM, ShipmentStatus.NO_STORED_SHIPMENT, null),
            new Candidate(SECOND, FROM, ShipmentStatus.ORDER_SYNC_UNCONFIRMED, STORED_AT),
            new Candidate(THIRD, FROM, ShipmentStatus.ORDER_SYNC_CONFIRMED, STORED_AT)
        );

        LoggedRequest orderRequest = onlyRequest(ORDER_PATH);
        assertThat(orderRequest.queryParameter("fromInclusive").values()).containsExactly(FROM.toString());
        assertThat(orderRequest.queryParameter("cutoffExclusive").values()).containsExactly(CUTOFF.toString());
        assertThat(orderRequest.queryParameter("limit").values()).containsExactly("3");
        assertServiceToken(orderRequest, "order-service");

        LoggedRequest shipmentRequest = onlyRequest(SHIPMENT_PATH);
        assertThat(shipmentRequest.queryParameter("ids").values()).containsExactly(String.join(",", FIRST, SECOND, THIRD));
        assertServiceToken(shipmentRequest, "delivery-service");
    }

    @Test
    void sendsTheMaximumOrderPageInOneDeliveryCall() {
        var ids = LongStream.range(1, 51).mapToObj(Long::toString).toList();
        reply(ORDER_PATH, 200, orderPage(ids.stream().map(FulfillmentEvidenceComparisonHttpTest::orderRow).collect(Collectors.joining(",")), false, false));
        reply(SHIPMENT_PATH, 200, shipmentPage(""));

        var result = useCase.compare(new FulfillmentEvidenceQuery(FROM, CUTOFF, 50));

        assertThat(result.truncated()).isFalse();
        assertThat(result.candidates()).extracting(Candidate::orderId).containsExactlyElementsOf(ids);
        assertThat(result.candidates()).allMatch(row -> row.shipmentStatus() == ShipmentStatus.NO_STORED_SHIPMENT);
        assertThat(onlyRequest(SHIPMENT_PATH).queryParameter("ids").values()).containsExactly(String.join(",", ids));
    }

    @Test
    void doesNotQueryDeliveryForAnEmptyOrderPageEvenWhenApprovalEvidenceIsMissing() {
        reply(ORDER_PATH, 200, orderPage("", false, true));

        var result = useCase.compare(query());

        assertThat(result.candidates()).isEmpty();
        assertThat(result.truncated()).isFalse();
        assertThat(result.missingApprovalEvidence()).isTrue();
        SERVER.verify(0, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)));
    }

    @Test
    void rejectsInvalidBoundsBeforeAnySourceRequest() {
        assertThatIllegalArgumentException().isThrownBy(() -> new FulfillmentEvidenceQuery(FROM, CUTOFF, 51));
        assertThatIllegalArgumentException().isThrownBy(() -> new FulfillmentEvidenceQuery(FROM, CUTOFF.plus(1, ChronoUnit.MICROS), 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new FulfillmentEvidenceQuery(FROM.plusNanos(1), CUTOFF, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new FulfillmentEvidenceQuery(FROM, FROM, 1));
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        assertThatIllegalArgumentException().isThrownBy(() -> useCase.compare(new FulfillmentEvidenceQuery(now, now.plusSeconds(3600), 1)));
        assertThat(SERVER.getAllServeEvents()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"ORDER,401,UNAUTHENTICATED", "ORDER,403,FORBIDDEN", "ORDER,400,REQUEST_REJECTED", "ORDER,503,UNAVAILABLE",
        "DELIVERY,401,UNAUTHENTICATED", "DELIVERY,403,FORBIDDEN", "DELIVERY,429,UNAVAILABLE", "DELIVERY,503,UNAVAILABLE"})
    void distinguishesWhichSourceDeniedOrFailed(Source source, int status, Reason reason) {
        if (source == Source.DELIVERY) {
            reply(ORDER_PATH, 200, orderPage(orderRow(FIRST), false, true));
        }
        reply(path(source), status, "{\"dataHeader\":{\"success\":false,\"resultMessage\":\"" + MARKER + "\"},\"dataBody\":null}");

        assertFailure(source, reason);

        SERVER.verify(source == Source.ORDER ? 0 : 1, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)));
    }

    @ParameterizedTest
    @MethodSource("invalidPayloads")
    void rejectsMalformedOrPartialSourceResponses(Source source, String response) {
        if (source == Source.DELIVERY) {
            reply(ORDER_PATH, 200, orderPage(orderRow(FIRST), false, false));
        }
        reply(path(source), 200, response);

        assertFailure(source, Reason.INVALID_RESPONSE);

        SERVER.verify(source == Source.ORDER ? 0 : 1, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)));
    }

    private static Stream<Arguments> invalidPayloads() {
        return Stream.of(
            Arguments.of(Source.ORDER, success("{\"candidates\":[],\"truncated\":false}")),
            Arguments.of(Source.ORDER, orderPage("", true, false)),
            Arguments.of(Source.ORDER, orderPage(orderRow(FIRST) + "," + orderRow(SECOND) + "," + orderRow(THIRD), false, false)),
            Arguments.of(Source.ORDER, orderPage(orderRow(FIRST).replace("\"" + FIRST + "\"", FIRST), false, false)),
            Arguments.of(Source.ORDER, orderPage(orderRow("0" + FIRST), false, false)),
            Arguments.of(Source.ORDER, orderPage(orderRow(FIRST).replace(FROM.toString(), CUTOFF.toString()), false, false)),
            Arguments.of(Source.ORDER, orderPage(orderRow(FIRST) + "," + orderRow(FIRST), false, false)),
            Arguments.of(Source.ORDER, orderPage(orderRow(SECOND) + "," + orderRow(FIRST), false, false)),
            Arguments.of(Source.ORDER, orderPage(orderRow(FIRST).replace(FROM.toString(), "2025-11-01T24:00:00Z"), false, false)),
            Arguments.of(Source.ORDER, orderPage("", false, false).replace("\"resultMessage\":null", "\"resultMessage\":\"error\"")),
            Arguments.of(Source.ORDER, orderPage("", false, false) + "{}"),
            Arguments.of(Source.ORDER, orderPage("", false, false).replace("\"truncated\":false", "\"truncated\":true,\"truncated\":false")),
            Arguments.of(Source.DELIVERY, shipmentPage(shipmentRow(SECOND, true))),
            Arguments.of(Source.DELIVERY, shipmentPage(shipmentRow(FIRST, true) + "," + shipmentRow(FIRST, false))),
            Arguments.of(Source.DELIVERY, shipmentPage(shipmentRow(FIRST, false).replace(",\"orderSynced\":false", ""))),
            Arguments.of(Source.DELIVERY, shipmentPage(shipmentRow(FIRST, false).replace("false", "\"false\""))),
            Arguments.of(Source.DELIVERY, shipmentPage(shipmentRow(FIRST, true).replace(STORED_AT.toString(), "not-an-instant"))),
            Arguments.of(Source.DELIVERY, shipmentPage(shipmentRow(FIRST, true).replace(STORED_AT.toString(), "2025-12-31T23:59:60Z"))),
            Arguments.of(Source.DELIVERY, shipmentPage("").replace("\"success\":true", "\"success\":false")),
            Arguments.of(Source.DELIVERY, success("{\"items\":null}"))
        );
    }

    @Test
    void classifiesAFeignDecodeFailureAsAnInvalidResponse() {
        reply(ORDER_PATH, 200, orderPage(orderRow(FIRST), false, false));
        SERVER.stubFor(get(urlPathEqualTo(SHIPMENT_PATH)).willReturn(aResponse()
            .withHeader("Content-Type", "application/json;charset=invalid-charset").withBody(shipmentPage(""))));

        assertFailure(Source.DELIVERY, Reason.INVALID_RESPONSE);
    }

    @Test
    void timeoutAndOpenCircuitStayUnavailable() {
        reply(ORDER_PATH, 200, orderPage(orderRow(FIRST), false, false));
        SERVER.stubFor(get(urlPathEqualTo(SHIPMENT_PATH)).willReturn(aResponse().withHeader("Content-Type", "application/json")
            .withFixedDelay(2500).withBody(shipmentPage(""))));

        assertFailure(Source.DELIVERY, Reason.UNAVAILABLE);
        SERVER.verify(1, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)).withQueryParam("ids", equalTo(FIRST)));

        registry.circuitBreaker(SHIPMENT_CIRCUIT).transitionToOpenState();
        assertFailure(Source.DELIVERY, Reason.UNAVAILABLE);
        SERVER.verify(1, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)));
    }

    @Test
    void syntheticScanUsesExplicitCutoffAndKeepsOnlyDocumentedReviewCandidates() {
        Instant cutoff = Instant.parse("2025-11-01T01:00:00.000001Z");
        Instant laterCutoff = cutoff.plus(1, ChronoUnit.MICROS);
        String boundary = "9007199254740996";
        String initialRows = orderRow(FIRST) + "," + orderRow(SECOND) + "," + orderRow(THIRD);
        String boundaryRow = orderRow(boundary).replace(FROM.toString(), cutoff.toString());
        replyToScanWindow(cutoff, orderPage(initialRows, false, false));
        replyToScanWindow(laterCutoff, orderPage(initialRows + "," + boundaryRow, false, false));
        reply(SHIPMENT_PATH, 200, shipmentPage(shipmentRow(FIRST, false) + "," + shipmentRow(SECOND, true)));

        var firstScan = new FulfillmentEvidenceQuery(FROM, cutoff, 4);
        var secondScan = new FulfillmentEvidenceQuery(FROM, laterCutoff, 4);
        var pending = new Candidate(FIRST, FROM, ShipmentStatus.ORDER_SYNC_UNCONFIRMED, STORED_AT);
        var review = new Candidate(THIRD, FROM, ShipmentStatus.NO_STORED_SHIPMENT, null);

        assertThat(syntheticScan(firstScan)).isEqualTo(new ScanReport(List.of(review), List.of(pending), false, false));
        assertThat(syntheticScan(secondScan)).isEqualTo(new ScanReport(
            List.of(review, new Candidate(boundary, cutoff, ShipmentStatus.NO_STORED_SHIPMENT, null)), List.of(pending), false, false));

        SERVER.verify(1, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)).withQueryParam("ids", equalTo(String.join(",", FIRST, SECOND, THIRD))));
        SERVER.verify(1, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)).withQueryParam("ids", equalTo(String.join(",", FIRST, SECOND, THIRD, boundary))));
        SERVER.verify(2, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
        SERVER.verify(2, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)));
    }

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void syntheticScanKeepsCoverageSignalsWhenItsReviewListIsEmpty(boolean truncated, boolean missingApproval) {
        reply(ORDER_PATH, 200, orderPage(orderRow(FIRST), truncated, missingApproval));
        reply(SHIPMENT_PATH, 200, shipmentPage(shipmentRow(FIRST, true)));

        var outcome = syntheticScan(new FulfillmentEvidenceQuery(FROM, CUTOFF, 1));

        assertThat(outcome).isInstanceOfSatisfying(ScanReport.class, report -> {
            assertThat(report.reviewCandidates()).isEmpty();
            assertThat(report.awaitingOrderSync()).isEmpty();
            assertThat(report.truncated()).isEqualTo(truncated);
            assertThat(report.missingApprovalEvidence()).isEqualTo(missingApproval);
            assertThat(report.canReportEmptyReview()).isEqualTo(!truncated && !missingApproval);
        });
    }

    @Test
    void syntheticScanKeepsReviewedEvidenceOnAnIncompletePage() {
        reply(ORDER_PATH, 200, orderPage(orderRow(FIRST), true, true));
        reply(SHIPMENT_PATH, 200, shipmentPage(""));

        assertThat(syntheticScan(new FulfillmentEvidenceQuery(FROM, CUTOFF, 1))).isEqualTo(new ScanReport(
            List.of(new Candidate(FIRST, FROM, ShipmentStatus.NO_STORED_SHIPMENT, null)), List.of(), true, true));
        onlyRequest(ORDER_PATH);
        onlyRequest(SHIPMENT_PATH);
    }

    @Test
    void syntheticScanReportsShipmentFailureSeparatelyAndReadsAgainOnTheNextExplicitRequest() {
        reply(ORDER_PATH, 200, orderPage(orderRow(FIRST), false, false));
        reply(SHIPMENT_PATH, 200, shipmentPage(""));
        var query = new FulfillmentEvidenceQuery(FROM, CUTOFF, 1);
        var review = new Candidate(FIRST, FROM, ShipmentStatus.NO_STORED_SHIPMENT, null);

        assertThat(syntheticScan(query)).isEqualTo(new ScanReport(List.of(review), List.of(), false, false));

        reply(SHIPMENT_PATH, 503, "{\"dataHeader\":{\"success\":false,\"resultCode\":\"DELIVERY_040\"},\"dataBody\":null}");
        assertThat(syntheticScan(query)).isEqualTo(new ScanFailure(Source.DELIVERY, Reason.UNAVAILABLE));
        SERVER.verify(2, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)));

        reply(SHIPMENT_PATH, 200, shipmentPage(shipmentRow(FIRST, true)));
        assertThat(syntheticScan(query)).isEqualTo(new ScanReport(List.of(), List.of(), false, false));
        SERVER.verify(3, getRequestedFor(urlPathEqualTo(ORDER_PATH)));
        SERVER.verify(3, getRequestedFor(urlPathEqualTo(SHIPMENT_PATH)));
    }

    private static void replyToScanWindow(Instant cutoff, String body) {
        SERVER.stubFor(get(urlPathEqualTo(ORDER_PATH)).withQueryParam("fromInclusive", equalTo(FROM.toString()))
            .withQueryParam("cutoffExclusive", equalTo(cutoff.toString())).withQueryParam("limit", equalTo("4"))
            .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(body)));
    }

    /** 명시적 입력 한 페이지의 보고 규칙을 연결하는 합성 소비자. */
    private ScanOutcome syntheticScan(FulfillmentEvidenceQuery approvedWindow) {
        try {
            var evidence = useCase.compare(approvedWindow);
            var reviewCandidates = evidence.candidates().stream().filter(row -> row.shipmentStatus() == ShipmentStatus.NO_STORED_SHIPMENT).toList();
            var awaitingOrderSync = evidence.candidates().stream().filter(row -> row.shipmentStatus() == ShipmentStatus.ORDER_SYNC_UNCONFIRMED).toList();
            return new ScanReport(reviewCandidates, awaitingOrderSync, evidence.truncated(), evidence.missingApprovalEvidence());
        } catch (FulfillmentEvidenceSourceException exception) {
            return new ScanFailure(exception.source(), exception.reason());
        }
    }

    private sealed interface ScanOutcome permits ScanReport, ScanFailure {
    }

    private record ScanReport(
        List<Candidate> reviewCandidates, List<Candidate> awaitingOrderSync, boolean truncated, boolean missingApprovalEvidence
    ) implements ScanOutcome {

        /** 호출자가 지정한 조회 범위의 검토 후보만 보고한다. */
        boolean canReportEmptyReview() {
            return reviewCandidates.isEmpty() && !truncated && !missingApprovalEvidence;
        }
    }

    private record ScanFailure(Source source, Reason reason) implements ScanOutcome {
    }

    private void assertFailure(Source source, Reason reason) {
        assertThatThrownBy(() -> useCase.compare(query())).isInstanceOfSatisfying(FulfillmentEvidenceSourceException.class, failure -> {
            assertThat(failure.source()).isEqualTo(source);
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.getMessage()).doesNotContain(MARKER, FIRST);
            assertThat(failure.getCause()).isNull();
        });
    }

    private static FulfillmentEvidenceQuery query() {
        return new FulfillmentEvidenceQuery(FROM, CUTOFF, 2);
    }

    private static String path(Source source) {
        return source == Source.ORDER ? ORDER_PATH : SHIPMENT_PATH;
    }

    private static void reply(String path, int status, String body) {
        SERVER.stubFor(get(urlPathEqualTo(path)).willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static LoggedRequest onlyRequest(String path) {
        List<LoggedRequest> requests = SERVER.findAll(getRequestedFor(urlPathEqualTo(path)));
        assertThat(requests).hasSize(1);
        return requests.getFirst();
    }

    private static void assertServiceToken(LoggedRequest request, String audience) {
        var authorization = request.getHeaders().getHeader("Authorization").values();
        assertThat(authorization).singleElement().asString().startsWith("Bearer ");
        var token = InternalTokenDecoderFactory.create(TestServiceTokens.properties(audience), Clock.systemUTC())
            .decode(authorization.getFirst().substring("Bearer ".length()));
        assertThat(token.getAudience()).containsExactly(audience);
        assertThat(token.getClaimAsString("iss")).isEqualTo("operations-service");
    }

    private static String success(String body) {
        return "{\"dataHeader\":{\"success\":true,\"resultCode\":null,\"resultMessage\":null,\"fieldErrors\":null},\"dataBody\":" + body + "}";
    }

    private static String orderPage(String rows, boolean truncated, boolean missing) {
        return success("{\"candidates\":[%s],\"truncated\":%b,\"missingApprovalEvidence\":%b}".formatted(rows, truncated, missing));
    }

    private static String orderRow(String id) {
        return "{\"orderId\":\"%s\",\"approvedAt\":\"%s\"}".formatted(id, FROM);
    }

    private static String shipmentPage(String rows) {
        return success("{\"items\":[" + rows + "]}");
    }

    private static String shipmentRow(String id, boolean synced) {
        return "{\"orderId\":\"%s\",\"shippedAt\":\"%s\",\"orderSynced\":%b}".formatted(id, STORED_AT, synced);
    }
}
