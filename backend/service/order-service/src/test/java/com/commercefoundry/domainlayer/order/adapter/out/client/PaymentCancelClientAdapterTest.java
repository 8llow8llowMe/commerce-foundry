package com.commercefoundry.domainlayer.order.adapter.out.client;

import static com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult.Outcome.NO_REFUND_CONFIRMED;
import static com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult.Outcome.REFUNDED;
import static com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult.Outcome.UNAVAILABLE;
import static com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult.Outcome.UNCONFIRMED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.adapter.out.client.feign.PaymentCancelClient;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentExternalRefundInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentManualNoRefundInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelVoidInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentExternalRefundInternalResponseSupport;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelQueryResult.Outcome;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.sun.net.httpserver.HttpServer;
import feign.Request;
import feign.RetryableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 Feign 파이프라인(서비스 토큰 · Jackson 3 · 기본 ErrorDecoder · 클라이언트별 타임아웃)으로 payment-service 흉내 서버의 결제 취소를 불러 본다 (#16 PR-2).
 * 요청 경로 · {@code Idempotency-Key = claimId} · 본문 계약, 200 = 성공, 016/017/019/001 = 종결 거절, 018 · 5xx · 401/403 · 타임아웃 · 서킷 · 계약 위반 = 미확정을 본다.
 * 타임아웃 시험이 길어지지 않게 read timeout 을 이 시험에서만 짧게 둔다(운영 값은 {@code application.yml} 10초).
 */
@SpringBootTest
@ActiveProfiles("test")
class PaymentCancelClientAdapterTest {

    private static final HttpServer SERVER = startServer();
    private static final AtomicReference<String> RESPONSE_BODY = new AtomicReference<>();
    private static final AtomicInteger RESPONSE_STATUS = new AtomicInteger(200);
    private static final AtomicInteger DELAY_MS = new AtomicInteger();
    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();
    private static final List<String> BODIES = new CopyOnWriteArrayList<>();
    private static final List<List<String>> KEYS = new CopyOnWriteArrayList<>();
    private static final List<List<String>> AUTHORIZATIONS = new CopyOnWriteArrayList<>();
    private static final long PAYMENT_ID = 4611686018427387906L;
    private static final long CLAIM_ID = 4611686018427387999L;
    private static final long ORDER_ID = 4611686018427387905L;
    private static final Money AMOUNT = Money.of(28_000, CurrencyCode.KRW);
    private static final String CIRCUIT = "payment-cancellation";
    private static final String VOID_CIRCUIT = "payment-cancellation-void";
    private static final String EXTERNAL_REFUND_CIRCUIT = "payment-cancellation-external-refund";

    @Autowired
    private PaymentCancelPort paymentCancelPort;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    private Environment environment;

    @Autowired
    private JsonMapper jsonMapper;

    @DynamicPropertySource
    static void paymentServiceUrl(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.paymentCancelClient.url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("spring.cloud.openfeign.client.config.paymentCancelClient.read-timeout", () -> "800");
    }

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v1/payments", exchange -> {
                REQUESTS.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath());
                KEYS.add(exchange.getRequestHeaders().getOrDefault("Idempotency-Key", List.of()));
                AUTHORIZATIONS.add(exchange.getRequestHeaders().getOrDefault("Authorization", List.of()));
                BODIES.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                try {
                    Thread.sleep(DELAY_MS.get());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = RESPONSE_BODY.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(RESPONSE_STATUS.get(), body.length == 0 ? -1 : body.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(body);
                }
            });
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @AfterAll
    static void stopServer() {
        SERVER.stop(0);
    }

    @BeforeEach
    void reset() {
        REQUESTS.clear();
        BODIES.clear();
        KEYS.clear();
        AUTHORIZATIONS.clear();
        RESPONSE_STATUS.set(200);
        RESPONSE_BODY.set(success());
        DELAY_MS.set(0);
        circuitBreakerRegistry.circuitBreaker(CIRCUIT).reset();
        circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).reset();
        circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).reset();
        circuitBreakerRegistry.circuitBreaker("payment-service").reset();
    }

    private static String success() {
        return """
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null,"fieldErrors":null},
             "dataBody":{"paymentId":"4611686018427387906","claimId":"4611686018427387999","status":"CANCELED","canceledAmount":28000,"futureField":1}}
            """;
    }

    private static String failure(String resultCode) {
        return "{\"dataHeader\":{\"success\":false,\"resultCode\":\"" + resultCode + "\",\"resultMessage\":\"RAW_REMOTE_MESSAGE\",\"fieldErrors\":null},\"dataBody\":null}";
    }

    private PaymentCancelQueryResult cancel() {
        return paymentCancelPort.cancel(PAYMENT_ID, CLAIM_ID, AMOUNT);
    }

    @Test
    @DisplayName("200 — POST /internal/v1/payments/{paymentId}/cancellations 에 서비스 토큰 · Idempotency-Key=claimId · {claimId, amount, currency} 를 싣고 성공이다")
    void succeeded() {
        assertThat(cancel()).isEqualTo(PaymentCancelQueryResult.succeeded());

        assertThat(REQUESTS).containsExactly("POST /internal/v1/payments/" + PAYMENT_ID + "/cancellations");
        assertThat(KEYS).containsExactly(List.of(Long.toString(CLAIM_ID)));
        JsonNode body = JsonMapper.builder().build().readTree(BODIES.getFirst());
        assertThat(body.path("claimId").asLong()).isEqualTo(CLAIM_ID);
        assertThat(body.path("amount").asLong()).isEqualTo(28_000);
        assertThat(body.path("currency").asString()).isEqualTo("KRW");
        assertThat(AUTHORIZATIONS).singleElement().satisfies(values -> {
            assertThat(values).hasSize(1);
            Jwt token = InternalTokenDecoderFactory.create(TestServiceTokens.properties("payment-service"), Clock.systemUTC())
                .decode(values.getFirst().substring("Bearer ".length()));
            assertThat(token.getAudience()).containsExactly("payment-service");
            assertThat(token.getClaimAsString("iss")).isEqualTo("order-service");
        });
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
        "409, PAYMENT_016, REJECTED",
        "409, PAYMENT_017, REJECTED",
        "409, PAYMENT_019, REJECTED",
        "404, PAYMENT_001, REJECTED",
        "503, PAYMENT_018, UNKNOWN",
        "500, X, UNKNOWN",
        "502, X, UNKNOWN",
        "401, SECURITY_007, UNKNOWN",
        "403, SECURITY_006, UNKNOWN"
    })
    @DisplayName("016 · 017 · 019 · 001 은 종결 거절(코드 그대로), 018 · 5xx · 401 · 403 은 미확정이다 — 한 번만 보낸다")
    void classifiesFailures(int status, String code, Outcome expected) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(failure(code));

        PaymentCancelQueryResult result = cancel();

        assertThat(result.outcome()).isEqualTo(expected);
        assertThat(result.failureCode()).isEqualTo(expected == Outcome.REJECTED ? code : null);
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest(name = "400 {0} → REJECTED")
    @CsvSource({"PAYMENT_100", "PAYMENT_115", "PAYMENT_199"})
    @DisplayName("400 의 payment 검증 코드(PAYMENT_1xx)는 종결 거절이다 — 요청을 바꾸지 않으면 같다")
    void validationErrorsAreRejected(String code) {
        RESPONSE_STATUS.set(400);
        RESPONSE_BODY.set(failure(code));

        assertThat(cancel()).isEqualTo(PaymentCancelQueryResult.rejected(code));
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> unclassifiedClientErrors() {
        return Stream.of(
            org.junit.jupiter.params.provider.Arguments.of(409, failure("PAYMENT_012")),
            org.junit.jupiter.params.provider.Arguments.of(409, ""),
            org.junit.jupiter.params.provider.Arguments.of(409, failure("attacker\\r\\nFORGED")),
            org.junit.jupiter.params.provider.Arguments.of(408, failure("X")),
            org.junit.jupiter.params.provider.Arguments.of(429, ""),
            org.junit.jupiter.params.provider.Arguments.of(404, ""),
            org.junit.jupiter.params.provider.Arguments.of(404, failure("GATEWAY_001")),
            org.junit.jupiter.params.provider.Arguments.of(400, ""),
            org.junit.jupiter.params.provider.Arguments.of(400, failure("PAYMENT_008")),
            org.junit.jupiter.params.provider.Arguments.of(422, failure("PAYMENT_115")));
    }

    @ParameterizedTest(name = "{0} {1} → UNKNOWN")
    @MethodSource("unclassifiedClientErrors")
    @DisplayName("허용 목록 밖의 4xx(409 PAYMENT_012 · 본문 없는 409 · 408 · 429 · 봉투 없는 404 · 그 밖)는 미확정이다 — 실패 코드를 남기지 않는다")
    void unclassifiedClientErrorsAreUnknown(int status, String body) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(body);

        PaymentCancelQueryResult result = cancel();

        assertThat(result).isEqualTo(PaymentCancelQueryResult.unknown());
        assertThat(result.failureCode()).isNull();
        assertThat(REQUESTS).hasSize(1);
    }

    @Test
    @DisplayName("운영 설정의 결제 취소 read timeout 은 10초다(기본 3초보다 길다)")
    void productionReadTimeoutIsLonger() throws Exception {
        var yaml = new org.springframework.boot.env.YamlPropertySourceLoader()
            .load("application", new org.springframework.core.io.ClassPathResource("application.yml")).getFirst();

        assertThat(yaml.getProperty("spring.cloud.openfeign.client.config.paymentCancelClient.read-timeout")).hasToString("10000");
        assertThat(yaml.getProperty("spring.cloud.openfeign.client.config.default.read-timeout")).hasToString("3000");
    }

    @Test
    @DisplayName("read timeout 은 미확정이다 — 같은 클레임으로 나중에 다시 보낸다. 운영 read timeout 은 기본 3초보다 길다")
    void timeoutIsUnknown() {
        DELAY_MS.set(1_200);

        assertThat(cancel()).isEqualTo(PaymentCancelQueryResult.unknown());
        assertThat(REQUESTS).hasSize(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(CIRCUIT).getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(circuitBreakerRegistry.circuitBreaker("payment-service").getMetrics().getNumberOfFailedCalls()).as("조회 서킷과 나뉜다").isZero();
        assertThat(environment.getProperty("spring.cloud.openfeign.client.config.default.read-timeout", Integer.class)).isEqualTo(3000);
    }

    @Test
    @DisplayName("서킷이 열려 있으면 부르지 않고 미확정이다")
    void circuitOpenSkipsTransport() {
        circuitBreakerRegistry.circuitBreaker(CIRCUIT).transitionToOpenState();

        assertThat(cancel()).isEqualTo(PaymentCancelQueryResult.unknown());
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    @DisplayName("4xx 는 서킷 실패로 세지 않는다")
    void clientErrorsDoNotCountAsCircuitFailures() {
        RESPONSE_STATUS.set(409);
        RESPONSE_BODY.set(failure("PAYMENT_016"));

        cancel();

        assertThat(circuitBreakerRegistry.circuitBreaker(CIRCUIT).getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @ParameterizedTest
    @MethodSource("contractViolations")
    @DisplayName("200 인데 계약과 다르면(다른 결제 · 다른 클레임 · 다른 금액 · 금액 없음 · 실패 봉투 · 본문 없음) 미확정이다 — 같은 키 재요청으로 다시 확인한다")
    void contractViolationIsUnknown(String body) {
        RESPONSE_BODY.set(body);

        assertThat(cancel()).isEqualTo(PaymentCancelQueryResult.unknown());
    }

    static Stream<String> contractViolations() {
        String valid = success();
        return Stream.of(
            valid.replace("\"paymentId\":\"4611686018427387906\"", "\"paymentId\":\"4611686018427387907\""),
            valid.replace("\"claimId\":\"4611686018427387999\"", "\"claimId\":\"1\""),
            valid.replace("\"canceledAmount\":28000", "\"canceledAmount\":27000"),
            valid.replace("\"canceledAmount\":28000,", ""),
            valid.replace("\"success\":true", "\"success\":false"),
            "{\"dataHeader\":{\"success\":true},\"dataBody\":null}",
            "null");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("로그에는 코드 모양의 resultCode 만 남고 원격 메시지 · 위조 줄바꿈은 남지 않는다")
    void logsOnlySanitizedCode(CapturedOutput output) {
        RESPONSE_STATUS.set(403);
        RESPONSE_BODY.set(failure("attacker\\r\\nFORGED_LINE"));

        assertThat(cancel()).isEqualTo(PaymentCancelQueryResult.unknown());
        assertThat(output.getAll()).contains("resultCode=<unrecognized>").doesNotContain("FORGED_LINE", "RAW_REMOTE_MESSAGE");
    }

    @Test
    @DisplayName("양수가 아닌 아이디 · 0원은 부르지 않는다")
    void rejectsInvalidArguments() {
        assertThatThrownBy(() -> paymentCancelPort.cancel(0, CLAIM_ID, AMOUNT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.cancel(PAYMENT_ID, 0, AMOUNT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.cancel(PAYMENT_ID, CLAIM_ID, Money.zero(CurrencyCode.KRW))).isInstanceOf(IllegalArgumentException.class);
        assertThat(REQUESTS).isEmpty();
    }

    // ---- 무환불 판정(void, #17 A4 · payment-guide.md §8-1) ----

    private static String voidBody(String outcome, String reason, String sealed) {
        return """
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null,"fieldErrors":null},
             "dataBody":{"paymentId":"4611686018427387906","claimId":"4611686018427387999","outcome":"%s","reason":"%s",
             "paymentStatus":{"code":"DONE","name":"결제 완료","description":"결제가 승인되었습니다."},
             "retainedAmount":{"amount":28000,"currency":"KRW"},"sealed":%s,"futureField":1}}
            """.formatted(outcome, reason, sealed);
    }

    private PaymentCancelVoidQueryResult confirmNoRefund() {
        return paymentCancelPort.confirmNoRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT);
    }

    @Test
    @DisplayName("void — POST .../cancellations/{claimId}/void 에 서비스 토큰 · {orderId, amount, currency} 를 싣고 멱등 키 헤더는 싣지 않는다. 봉인된 확정은 NO_REFUND_CONFIRMED 다")
    void voidRequestContract() {
        RESPONSE_BODY.set(voidBody("NO_REFUND_CONFIRMED", "CLAIM_NEVER_REQUESTED", "true"));

        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(NO_REFUND_CONFIRMED, "CLAIM_NEVER_REQUESTED"));

        assertThat(REQUESTS).containsExactly("POST /internal/v1/payments/" + PAYMENT_ID + "/cancellations/" + CLAIM_ID + "/void");
        assertThat(KEYS).as("멱등 키 헤더가 없다 — 경로의 claimId 가 키다").containsExactly(List.of());
        JsonNode body = JsonMapper.builder().build().readTree(BODIES.getFirst());
        assertThat(body.path("orderId").asLong()).isEqualTo(ORDER_ID);
        assertThat(body.path("amount").asLong()).isEqualTo(28_000);
        assertThat(body.path("currency").asString()).isEqualTo("KRW");
        assertThat(body.has("claimId")).as("claimId 는 경로에만 싣는다").isFalse();
        assertThat(AUTHORIZATIONS).singleElement().satisfies(values -> {
            Jwt token = InternalTokenDecoderFactory.create(TestServiceTokens.properties("payment-service"), Clock.systemUTC())
                .decode(values.getFirst().substring("Bearer ".length()));
            assertThat(token.getAudience()).containsExactly("payment-service");
        });
    }

    @ParameterizedTest(name = "{0} · {1} · sealed={2} → {3} ({4})")
    @CsvSource({
        "NO_REFUND_CONFIRMED, PG_REJECTED, true, NO_REFUND_CONFIRMED, PG_REJECTED",
        "REFUNDED, CLAIM_REFUND_SUCCEEDED, false, REFUNDED, CLAIM_REFUND_SUCCEEDED",
        "REFUNDED, CLAIM_REFUNDED_EXTERNALLY, false, REFUNDED, CLAIM_REFUNDED_EXTERNALLY",
        "UNCONFIRMED, CLAIM_REFUND_PENDING, false, UNCONFIRMED, CLAIM_REFUND_PENDING",
        "UNCONFIRMED, PG_LEDGER_MISMATCH, true, UNCONFIRMED, PG_LEDGER_MISMATCH",
        "UNCONFIRMED, RETAINED_SHORT, false, UNCONFIRMED, RETAINED_SHORT",
        "UNCONFIRMED, PG_UNAVAILABLE, false, UNAVAILABLE, PG_UNAVAILABLE",
        "UNCONFIRMED, PG_UNAVAILABLE, true, UNAVAILABLE, PG_UNAVAILABLE",
        // #795 — 결제사 조회로 확인할 수 없는 결제는 '환불 없음' 수동 확정 안내(ORDER_078)를 고를 수 있게 따로 옮긴다
        "UNCONFIRMED, PG_CHECK_UNSUPPORTED, false, UNVERIFIABLE, PG_CHECK_UNSUPPORTED",
        "UNCONFIRMED, PG_CHECK_UNSUPPORTED, true, UNVERIFIABLE, PG_CHECK_UNSUPPORTED"
    })
    @DisplayName("void 판정은 outcome 그대로 옮기되, PG 잔액 조회 장애(PG_UNAVAILABLE)만 UNAVAILABLE, 조회 불가 결제(PG_CHECK_UNSUPPORTED)만 UNVERIFIABLE 이다 — 한 번만 보낸다")
    void voidOutcomes(String outcome, String reason, String sealed, PaymentCancelVoidQueryResult.Outcome expected, String expectedReason) {
        RESPONSE_BODY.set(voidBody(outcome, reason, sealed));

        PaymentCancelVoidQueryResult result = confirmNoRefund();

        assertThat(result).isEqualTo(new PaymentCancelVoidQueryResult(expected, expectedReason));
        assertThat(result.isNoRefundConfirmed()).isEqualTo(expected == NO_REFUND_CONFIRMED);
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest(name = "{0} · {1} → {2}")
    @CsvSource({"NO_REFUND_CONFIRMED, MANUAL_CONFIRMATION, NO_REFUND_CONFIRMED", "UNCONFIRMED, PG_CHECK_UNSUPPORTED, UNVERIFIABLE"})
    @DisplayName("공통 판정 봉투 — sealed=true여도 outcome이 무환불 확정일 때만 취소 거절을 허용한다")
    void sharedNoRefundEnvelopeRequiresConfirmedOutcome(String outcome, String reason, PaymentCancelVoidQueryResult.Outcome expected) {
        // #1071의 별도 수동 봉인 명령도 이 판정 봉투를 사용한다. HTTP 대역으로 공통 파싱만 검증하며 일반 /void의 MANUAL_CONFIRMATION 반환을 전제하지 않는다.
        RESPONSE_BODY.set(voidBody(outcome, reason, "true"));

        PaymentCancelVoidQueryResult result = confirmNoRefund();

        assertThat(result).isEqualTo(new PaymentCancelVoidQueryResult(expected, reason));
        assertThat(result.isNoRefundConfirmed()).isEqualTo(expected == NO_REFUND_CONFIRMED);
    }

    @ParameterizedTest(name = "{0} {1} → UNCONFIRMED")
    @CsvSource({"404, PAYMENT_001", "409, PAYMENT_019", "409, PAYMENT_017", "409, PAYMENT_012", "400, PAYMENT_101", "400, PAYMENT_123"})
    @DisplayName("void 의 PAYMENT_* 4xx 는 UNCONFIRMED(확인하지 못함)이고 사유는 그 코드다 — 서킷 실패로 세지 않는다")
    void voidPaymentClientErrorsAreUnconfirmed(int status, String code) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(failure(code));

        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(UNCONFIRMED, code));
        assertThat(REQUESTS).hasSize(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isZero();
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> voidUnclassifiedClientErrors() {
        return Stream.of(
            org.junit.jupiter.params.provider.Arguments.of(401, failure("SECURITY_007")),
            org.junit.jupiter.params.provider.Arguments.of(403, failure("SECURITY_006")),
            org.junit.jupiter.params.provider.Arguments.of(404, ""),
            org.junit.jupiter.params.provider.Arguments.of(404, failure("GATEWAY_001")),
            org.junit.jupiter.params.provider.Arguments.of(408, failure("X")),
            org.junit.jupiter.params.provider.Arguments.of(409, failure("attacker\\r\\nFORGED")),
            org.junit.jupiter.params.provider.Arguments.of(429, ""));
    }

    @ParameterizedTest(name = "{0} {1} → UNAVAILABLE")
    @MethodSource("voidUnclassifiedClientErrors")
    @DisplayName("void 의 PAYMENT_ 코드 없는 4xx(401 · 403 · 봉투 없는 404 · 다른 도메인 코드 · 408 · 429)는 판정을 받지 못한 UNAVAILABLE 이다")
    void voidUnclassifiedClientErrorsAreUnavailable(int status, String body) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(body);

        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(UNAVAILABLE, "CLIENT_ERROR"));
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest(name = "{0} {1} → UNAVAILABLE")
    @CsvSource({"500, X", "502, X", "503, PAYMENT_018"})
    @DisplayName("void 의 5xx 는 UNAVAILABLE 이고 void 서킷 실패로 센다 — 환불 실행 서킷과 나뉜다")
    void voidServerErrorsAreUnavailable(int status, String code) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(failure(code));

        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(UNAVAILABLE, "SERVER_ERROR"));
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(CIRCUIT).getMetrics().getNumberOfFailedCalls()).as("환불 실행 서킷과 나뉜다").isZero();
    }

    @Test
    @DisplayName("void 의 read timeout 은 UNAVAILABLE 이다 — 같은 클라이언트(paymentCancelClient) 타임아웃을 쓴다")
    void voidTimeoutIsUnavailable() {
        DELAY_MS.set(1_200);

        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(UNAVAILABLE, "TRANSPORT_FAILURE"));
        assertThat(REQUESTS).hasSize(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(CIRCUIT).getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    @DisplayName("void 서킷이 열려 있으면 부르지 않고 UNAVAILABLE 이다 — 환불 실행 서킷이 열려 있어도 void 는 부른다")
    void voidCircuitOpenSkipsTransport() {
        circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).transitionToOpenState();

        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(UNAVAILABLE, "CIRCUIT_OPEN"));
        assertThat(REQUESTS).isEmpty();

        circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).reset();
        circuitBreakerRegistry.circuitBreaker(CIRCUIT).transitionToOpenState();
        RESPONSE_BODY.set(voidBody("NO_REFUND_CONFIRMED", "PG_REJECTED", "true"));
        assertThat(confirmNoRefund().isNoRefundConfirmed()).isTrue();
        assertThat(REQUESTS).hasSize(1);
    }

    @Test
    @DisplayName("void 서킷은 연속 3회 실패에 60초 열리고(반열림 시험 1회) 4xx 는 세지 않는다 — yml 바인딩 결과를 본다")
    void voidCircuitOpensAfterThreeConsecutiveFailures() {
        CircuitBreakerConfig config = circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getCircuitBreakerConfig();
        assertThat(environment.getProperty("resilience4j.circuitbreaker.instances." + VOID_CIRCUIT + ".base-config")).isEqualTo("default");
        assertThat(config.getSlidingWindowSize()).isEqualTo(3);
        assertThat(config.getMinimumNumberOfCalls()).isEqualTo(3);
        assertThat(config.getFailureRateThreshold()).isEqualTo(100f);
        assertThat(config.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(1);
        assertThat(config.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(Duration.ofSeconds(60).toMillis());

        RESPONSE_STATUS.set(409);
        RESPONSE_BODY.set(failure("PAYMENT_019"));
        for (int call = 0; call < 3; call++) {
            confirmNoRefund();
        }
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getState()).as("4xx 는 세지 않는다").isEqualTo(CircuitBreaker.State.CLOSED);

        RESPONSE_STATUS.set(503);
        RESPONSE_BODY.set(failure("X"));
        confirmNoRefund();
        confirmNoRefund();
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getState()).as("2회로는 열리지 않는다").isEqualTo(CircuitBreaker.State.CLOSED);
        confirmNoRefund();
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int sent = REQUESTS.size();
        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(UNAVAILABLE, "CIRCUIT_OPEN"));
        assertThat(REQUESTS).hasSize(sent);
        assertThat(circuitBreakerRegistry.circuitBreaker(CIRCUIT).getState()).as("환불 실행 서킷은 그대로").isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @ParameterizedTest
    @MethodSource("voidContractViolations")
    @DisplayName("void 200 인데 계약과 다르면(다른 결제 · 다른 클레임 · 모르는 outcome · 봉인 아닌 확정 · 실패 봉투 · 본문 없음) 확정하지 않고 UNAVAILABLE 이다")
    void voidContractViolationIsUnavailable(String body) {
        RESPONSE_BODY.set(body);

        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(UNAVAILABLE, "CONTRACT_VIOLATION"));
    }

    static Stream<String> voidContractViolations() {
        String valid = voidBody("NO_REFUND_CONFIRMED", "CLAIM_NEVER_REQUESTED", "true");
        return Stream.of(
            valid.replace("\"paymentId\":\"4611686018427387906\"", "\"paymentId\":\"4611686018427387907\""),
            valid.replace("\"claimId\":\"4611686018427387999\"", "\"claimId\":\"4611686018427387998\""),
            valid.replace("\"claimId\":\"4611686018427387999\",", ""),
            valid.replace("\"outcome\":\"NO_REFUND_CONFIRMED\"", "\"outcome\":\"no_refund_confirmed\""),
            valid.replace("\"outcome\":\"NO_REFUND_CONFIRMED\"", "\"outcome\":\"NO_REFUND_CONFIRMED \""),
            valid.replace("\"outcome\":\"NO_REFUND_CONFIRMED\"", "\"outcome\":\"VOIDED\""),
            valid.replace("\"outcome\":\"NO_REFUND_CONFIRMED\",", ""),
            valid.replace("\"sealed\":true", "\"sealed\":false"),
            valid.replace("\"sealed\":true", "\"sealed\":null"),
            valid.replace("\"sealed\":true,", ""),
            valid.replace("\"success\":true", "\"success\":false"),
            "{\"dataHeader\":{\"success\":true},\"dataBody\":null}",
            "null");
    }

    @Test
    @DisplayName("void 200 의 본문이 JSON 이 아니면 확정하지 않는다(UNAVAILABLE)")
    void voidUndecodableBodyIsUnavailable() {
        RESPONSE_BODY.set("not-json");

        assertThat(confirmNoRefund().outcome()).isEqualTo(UNAVAILABLE);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("void 판정 이유는 코드 모양일 때만 싣고 로그에 남긴다 — 위조 줄바꿈 · 원격 메시지는 남지 않고, 빈 이유는 UNSPECIFIED 다")
    void voidReasonIsSanitized(CapturedOutput output) {
        RESPONSE_BODY.set(voidBody("REFUNDED", "attacker\\r\\nFORGED_LINE", "false"));
        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(REFUNDED, "UNRECOGNIZED"));

        RESPONSE_BODY.set(voidBody("UNCONFIRMED", "", "false"));
        assertThat(confirmNoRefund()).isEqualTo(new PaymentCancelVoidQueryResult(UNCONFIRMED, "UNSPECIFIED"));

        RESPONSE_STATUS.set(409);
        RESPONSE_BODY.set(failure("PAYMENT_019"));
        confirmNoRefund();
        assertThat(output.getAll()).contains("reason=UNRECOGNIZED", "resultCode=PAYMENT_019").doesNotContain("FORGED_LINE", "RAW_REMOTE_MESSAGE");
    }

    @Test
    @DisplayName("void 는 양수가 아닌 결제 · 주문 · 클레임 아이디 · 0원이면 부르지 않는다")
    void voidRejectsInvalidArguments() {
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefund(0, ORDER_ID, CLAIM_ID, AMOUNT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefund(PAYMENT_ID, 0, CLAIM_ID, AMOUNT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefund(PAYMENT_ID, ORDER_ID, 0, AMOUNT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, Money.zero(CurrencyCode.KRW)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, null)).isInstanceOf(NullPointerException.class);
        assertThat(REQUESTS).isEmpty();
    }

    // ---- 외부 확인 환불 기록(external-refund, #693 · payment-guide.md §8) ----

    /** 원문이 로그 · 예외에 남지 않는지 보려고 다른 곳에 나오지 않는 값을 쓴다 (#879). */
    private static final UnreconciledRefundEvidence EVIDENCE =
        new UnreconciledRefundEvidence(9_001, " 합성 사유  원문 ", LocalDate.of(2026, 1, 5), "SYNTH-TRANSFER-01");

    /** {@code reason} · {@code channel} 이 null 이면 JSON {@code null} 로 싣는다. {@code pgReconciled} 칸이 없는 이전 payment 의 응답이다. */
    private static String externalRefundBody(String outcome, String reason, String channel) {
        return """
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null,"fieldErrors":null},
             "dataBody":{"paymentId":"4611686018427387906","claimId":"4611686018427387999","outcome":"%s","reason":%s,"channel":%s,
             "paymentStatus":{"code":"PARTIAL_CANCELED","name":"부분 취소","description":"승인 금액 중 일부가 취소되었습니다."},
             "refundedAmount":{"amount":28000,"currency":"KRW"},"retainedAmount":{"amount":72000,"currency":"KRW"},"futureField":1}}
            """.formatted(outcome, jsonStringOrNull(reason), jsonStringOrNull(channel));
    }

    /** {@code pgReconciled} 를 답하는 payment 의 응답 (#879). */
    private static String externalRefundBody(String outcome, String reason, String channel, Boolean pgReconciled) {
        return externalRefundBody(outcome, reason, channel).replace("\"futureField\":1", "\"pgReconciled\":" + pgReconciled);
    }

    private static String jsonStringOrNull(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private PaymentExternalRefundQueryResult recordExternalRefund(ManualRefundChannel channel) {
        return paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, channel, null);
    }

    private PaymentExternalRefundQueryResult recordExternalRefund() {
        return recordExternalRefund(ManualRefundChannel.PG);
    }

    @ParameterizedTest(name = "{0} → channel \"{1}\"")
    @CsvSource({"PG, PG", "OFF_PG, OFF_PG"})
    @DisplayName("external-refund — POST .../cancellations/{claimId}/external-refund 에 서비스 토큰 · {orderId, amount, currency, channel} 을 싣고 멱등 키 헤더는 싣지 않는다")
    void externalRefundRequestContract(ManualRefundChannel channel, String wireChannel) {
        RESPONSE_BODY.set(externalRefundBody("RECORDED", "PG_VERIFIED", wireChannel));

        assertThat(recordExternalRefund(channel)).isEqualTo(PaymentExternalRefundQueryResult.recorded(channel, null, "PG_VERIFIED"));

        assertThat(REQUESTS).containsExactly("POST /internal/v1/payments/" + PAYMENT_ID + "/cancellations/" + CLAIM_ID + "/external-refund");
        assertThat(KEYS).as("멱등 키 헤더가 없다 — 경로의 claimId 가 키다").containsExactly(List.of());
        JsonNode body = JsonMapper.builder().build().readTree(BODIES.getFirst());
        assertThat(body.path("orderId").asLong()).isEqualTo(ORDER_ID);
        assertThat(body.path("amount").asLong()).isEqualTo(28_000);
        assertThat(body.path("currency").asString()).isEqualTo("KRW");
        assertThat(body.path("channel").asString()).isEqualTo(wireChannel);
        assertThat(body.has("claimId")).as("claimId 는 경로에만 싣는다").isFalse();
        assertThat(body.has("paymentId")).as("paymentId 는 경로에만 싣는다").isFalse();
        assertThat(AUTHORIZATIONS).singleElement().satisfies(values -> {
            Jwt token = InternalTokenDecoderFactory.create(TestServiceTokens.properties("payment-service"), Clock.systemUTC())
                .decode(values.getFirst().substring("Bearer ".length()));
            assertThat(token.getAudience()).containsExactly("payment-service");
        });
    }

    /** 근거 칸이 생기기 전의 요청 본문 모양 (#693) — 근거 없는 요청이 바이트까지 그대로인지 대조한다. */
    private record ExternalRefundRequestBeforeEvidence(long orderId, long amount, CurrencyCode currency, String channel) {
    }

    @ParameterizedTest
    @EnumSource(ManualRefundChannel.class)
    @DisplayName("external-refund — 근거가 없으면 본문이 근거 칸이 생기기 전과 바이트까지 같다: 네 칸만 있고 null 칸을 쓰지 않는다 (#879)")
    void externalRefundBodyWithoutEvidenceIsUnchanged(ManualRefundChannel channel) {
        RESPONSE_BODY.set(externalRefundBody("RECORDED", "PG_VERIFIED", channel.name()));

        recordExternalRefund(channel);

        assertThat(BODIES).containsExactly(
            jsonMapper.writeValueAsString(new ExternalRefundRequestBeforeEvidence(ORDER_ID, AMOUNT.amount(), AMOUNT.currency(), channel.name())));
        assertThat(BODIES.getFirst())
            .isEqualTo("{\"orderId\":4611686018427387905,\"amount\":28000,\"currency\":\"KRW\",\"channel\":\"" + channel.name() + "\"}");
    }

    @Test
    @DisplayName("external-refund — 근거가 있으면 actorId(정수) · reason(다듬지 않은 원문) · refundedOn(YYYY-MM-DD) · transferReference 네 칸을 함께 싣고 나머지 칸은 그대로다 (#879)")
    void externalRefundBodyWithEvidence() {
        RESPONSE_BODY.set(externalRefundBody("RECORDED", "UNRECONCILED_EVIDENCE", "OFF_PG", false));

        assertThat(paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ManualRefundChannel.OFF_PG, EVIDENCE))
            .isEqualTo(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.OFF_PG, false, "UNRECONCILED_EVIDENCE"));

        JsonNode body = JsonMapper.builder().build().readTree(BODIES.getFirst());
        assertThat(body.propertyNames())
            .containsExactlyInAnyOrder("orderId", "amount", "currency", "channel", "actorId", "reason", "refundedOn", "transferReference");
        assertThat(body.path("orderId").asLong()).isEqualTo(ORDER_ID);
        assertThat(body.path("amount").asLong()).isEqualTo(28_000);
        assertThat(body.path("currency").asString()).isEqualTo("KRW");
        assertThat(body.path("channel").asString()).isEqualTo("OFF_PG");
        assertThat(body.path("actorId").isIntegralNumber()).isTrue();
        assertThat(body.path("actorId").asLong()).isEqualTo(9_001);
        assertThat(body.path("reason").asString()).isEqualTo(EVIDENCE.reason());
        assertThat(body.path("refundedOn").asString()).isEqualTo("2026-01-05");
        assertThat(body.path("transferReference").asString()).isEqualTo("SYNTH-TRANSFER-01");
    }

    @ParameterizedTest(name = "RECORDED · {0} · {1} · pgReconciled={2}")
    @CsvSource({
        "PG_VERIFIED, PG, true",
        "PG_VERIFIED, OFF_PG, true",
        "CLAIM_ALREADY_RECORDED, PG, true",
        "CLAIM_ALREADY_RECORDED, OFF_PG, true",
        "CLAIM_ALREADY_RECORDED, OFF_PG, false",
        "CLAIM_ALREADY_RECORDED, OFF_PG, ",
        "UNRECONCILED_EVIDENCE, OFF_PG, false"
    })
    @DisplayName("external-refund 의 대조 여부(pgReconciled)는 답한 그대로 옮긴다 — 재요청(CLAIM_ALREADY_RECORDED)도 false 를 그대로, 모름은 null 이다 (#879)")
    void externalRefundPgReconciledIsPassedThrough(String reason, ManualRefundChannel channel, Boolean pgReconciled) {
        RESPONSE_BODY.set(externalRefundBody("RECORDED", reason, channel.name(), pgReconciled));

        assertThat(recordExternalRefund(channel)).isEqualTo(PaymentExternalRefundQueryResult.recorded(channel, pgReconciled, reason));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("external-refund 의 근거 값은 성공 · 거절 · 4xx · 5xx 어느 쪽이든 로그에 남지 않고, 요청 DTO 의 toString 에도 없다 (#879)")
    void externalRefundEvidenceIsNeverLogged(CapturedOutput output) {
        String[] secrets = {EVIDENCE.reason().strip(), EVIDENCE.transferReference(), EVIDENCE.refundedOn().toString()};
        RESPONSE_BODY.set(externalRefundBody("RECORDED", "UNRECONCILED_EVIDENCE", "OFF_PG", false));
        paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ManualRefundChannel.OFF_PG, EVIDENCE);
        RESPONSE_BODY.set(externalRefundBody("UNCONFIRMED", "EVIDENCE_CONFLICT", null, null));
        paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ManualRefundChannel.OFF_PG, EVIDENCE);
        RESPONSE_STATUS.set(400);
        RESPONSE_BODY.set(failure("PAYMENT_135"));
        paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ManualRefundChannel.OFF_PG, EVIDENCE);
        RESPONSE_STATUS.set(500);
        paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ManualRefundChannel.OFF_PG, EVIDENCE);

        assertThat(BODIES).hasSize(4).allSatisfy(body -> assertThat(body).contains(secrets));
        assertThat(output.getAll()).contains("group=EVIDENCE_CONFLICT", "resultCode=PAYMENT_135").doesNotContain(secrets);
        assertThat(new PaymentExternalRefundInternalRequest(ORDER_ID, 28_000, CurrencyCode.KRW, "OFF_PG", EVIDENCE.actorId(), EVIDENCE.reason(),
            EVIDENCE.refundedOn().toString(), EVIDENCE.transferReference()).toString()).contains("evidence=present").doesNotContain(secrets)
            .doesNotContain("9001");
    }

    @ParameterizedTest(name = "{0} · {1} · channel={2} → {3} {4} {5} ({6})")
    @CsvSource({
        "RECORDED, PG_VERIFIED, PG, RECORDED, PG, , PG_VERIFIED",
        "RECORDED, PG_VERIFIED, OFF_PG, RECORDED, OFF_PG, , PG_VERIFIED",
        "RECORDED, CLAIM_ALREADY_RECORDED, OFF_PG, RECORDED, OFF_PG, , CLAIM_ALREADY_RECORDED",
        "ALREADY_REFUNDED, CLAIM_REFUND_SUCCEEDED, , ALREADY_REFUNDED, , , CLAIM_REFUND_SUCCEEDED",
        "UNCONFIRMED, CLAIM_REFUND_PENDING, , UNCONFIRMED, , WAITING, CLAIM_REFUND_PENDING",
        "UNCONFIRMED, REJECTION_SETTLING, , UNCONFIRMED, , WAITING, REJECTION_SETTLING",
        "UNCONFIRMED, OTHER_CANCEL_PENDING, , UNCONFIRMED, , OTHER_REFUND_IN_PROGRESS, OTHER_CANCEL_PENDING",
        "UNCONFIRMED, LEDGER_CHANGED, , UNCONFIRMED, , OTHER_REFUND_IN_PROGRESS, LEDGER_CHANGED",
        "UNCONFIRMED, PG_LEDGER_MISMATCH, , UNCONFIRMED, , CHANNEL_MISMATCH, PG_LEDGER_MISMATCH",
        "UNCONFIRMED, PG_LEDGER_MISMATCH, OFF_PG, UNCONFIRMED, , CHANNEL_MISMATCH, PG_LEDGER_MISMATCH",
        "UNCONFIRMED, CLAIM_VOIDED, , UNCONFIRMED, , SEALED, CLAIM_VOIDED",
        "UNCONFIRMED, PAYMENT_STATE_UNSUPPORTED, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, PAYMENT_STATE_UNSUPPORTED",
        "UNCONFIRMED, CLAIM_STATE_UNSUPPORTED, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, CLAIM_STATE_UNSUPPORTED",
        "UNCONFIRMED, RETAINED_SHORT, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, RETAINED_SHORT",
        "UNCONFIRMED, PG_CHECK_UNSUPPORTED, , UNCONFIRMED, , UNVERIFIABLE, PG_CHECK_UNSUPPORTED",
        "UNCONFIRMED, EVIDENCE_CONFLICT, , UNCONFIRMED, , EVIDENCE_CONFLICT, EVIDENCE_CONFLICT",
        "UNCONFIRMED, EVIDENCE_DATE_INVALID, , UNCONFIRMED, , EVIDENCE_DATE_INVALID, EVIDENCE_DATE_INVALID",
        "UNCONFIRMED, LOCAL_LEDGER_MISMATCH, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, LOCAL_LEDGER_MISMATCH",
        "UNCONFIRMED, PG_UNAVAILABLE, , UNAVAILABLE, , , PG_UNAVAILABLE",
        "UNCONFIRMED, PG_VERIFIED, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, PG_VERIFIED",
        "UNCONFIRMED, CLAIM_ALREADY_RECORDED, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, CLAIM_ALREADY_RECORDED",
        "UNCONFIRMED, CLAIM_REFUND_SUCCEEDED, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, CLAIM_REFUND_SUCCEEDED",
        "UNCONFIRMED, UNRECONCILED_EVIDENCE, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, UNRECONCILED_EVIDENCE",
        "UNCONFIRMED, FUTURE_REASON, , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, FUTURE_REASON",
        "UNCONFIRMED, , , UNCONFIRMED, , PAYMENT_RECORD_ANOMALY, UNSPECIFIED"
    })
    @DisplayName("external-refund 판정은 outcome 그대로 옮기고 미확정 이유는 안내 묶음으로 묶는다 — PG_UNAVAILABLE 만 UNAVAILABLE, 모르는 · 없는 이유는 결제 기록 이상이다. 한 번만 보낸다")
    void externalRefundOutcomes(
        String outcome, String reason, String channel,
        PaymentExternalRefundQueryResult.Outcome expected, ManualRefundChannel expectedChannel, UnconfirmedReason expectedGroup, String expectedReason
    ) {
        RESPONSE_BODY.set(externalRefundBody(outcome, reason, channel));

        PaymentExternalRefundQueryResult result = recordExternalRefund();

        assertThat(result).isEqualTo(new PaymentExternalRefundQueryResult(expected, expectedChannel, null, expectedGroup, expectedReason));
        assertThat(result.isRefundConfirmed())
            .isEqualTo(expected == PaymentExternalRefundQueryResult.Outcome.RECORDED || expected == PaymentExternalRefundQueryResult.Outcome.ALREADY_REFUNDED);
        assertThat(REQUESTS).hasSize(1);
    }

    @Test
    @DisplayName("external-refund 의 RECORDED 경로는 원장의 정본이다 — 신고한 경로(PG)와 달라도 기록된 경로(OFF_PG)를 그대로 싣는다")
    void externalRefundRecordedChannelIsLedgerChannel() {
        RESPONSE_BODY.set(externalRefundBody("RECORDED", "CLAIM_ALREADY_RECORDED", "OFF_PG"));

        assertThat(recordExternalRefund(ManualRefundChannel.PG))
            .isEqualTo(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.OFF_PG, null, "CLAIM_ALREADY_RECORDED"));
    }

    @ParameterizedTest(name = "{0} {1} → UNCONFIRMED · {2}")
    @CsvSource({
        "404, PAYMENT_001, PAYMENT_RECORD_ANOMALY",
        "409, PAYMENT_019, PAYMENT_RECORD_ANOMALY",
        "409, PAYMENT_017, PAYMENT_RECORD_ANOMALY",
        "400, PAYMENT_101, PAYMENT_RECORD_ANOMALY",
        "400, PAYMENT_124, PAYMENT_RECORD_ANOMALY",
        "400, PAYMENT_132, PAYMENT_RECORD_ANOMALY",
        "400, PAYMENT_133, PAYMENT_RECORD_ANOMALY",
        "400, PAYMENT_134, PAYMENT_RECORD_ANOMALY",
        "400, PAYMENT_135, PAYMENT_RECORD_ANOMALY",
        "409, PAYMENT_012, OTHER_REFUND_IN_PROGRESS"
    })
    @DisplayName("external-refund 의 PAYMENT_* 4xx 는 UNCONFIRMED 이고 사유는 그 코드다 — 요청 겹침 012 만 다른 환불 진행 중, 나머지는 결제 기록 이상. 서킷 실패로 세지 않는다")
    void externalRefundPaymentClientErrorsAreUnconfirmed(int status, String code, UnconfirmedReason expectedGroup) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(failure(code));

        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unconfirmed(expectedGroup, code));
        assertThat(REQUESTS).hasSize(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({"404, PAYMENT_001, ERROR", "409, PAYMENT_017, ERROR", "409, PAYMENT_019, ERROR", "400, PAYMENT_101, ERROR", "409, PAYMENT_012, WARN"})
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("external-refund 의 PAYMENT_001 · 017 · 019 · 1xx 는 error, 요청 겹침 PAYMENT_012 는 warn 로그다")
    void externalRefundPaymentClientErrorLogLevel(int status, String code, String level, CapturedOutput output) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(failure(code));

        recordExternalRefund();

        List<String> lines = output.getAll().lines().filter(line -> line.contains("rejected external refund") && line.contains("resultCode=" + code)).toList();
        String otherLevel = "ERROR".equals(level) ? "WARN" : "ERROR";
        assertThat(lines).singleElement().asString().contains(level).doesNotContain(otherLevel, "RAW_REMOTE_MESSAGE");
    }

    @ParameterizedTest(name = "{0} {1} → UNAVAILABLE")
    @MethodSource("voidUnclassifiedClientErrors")
    @DisplayName("external-refund 의 PAYMENT_ 코드 없는 4xx(401 · 403 · 봉투 없는 404 · 다른 도메인 코드 · 408 · 429)는 판정을 받지 못한 UNAVAILABLE 이다 — void 와 같은 표")
    void externalRefundUnclassifiedClientErrorsAreUnavailable(int status, String body) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(body);

        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unavailable("CLIENT_ERROR"));
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest(name = "{0} {1} → UNAVAILABLE")
    @CsvSource({"500, X", "502, X", "503, PAYMENT_018"})
    @DisplayName("external-refund 의 5xx 는 UNAVAILABLE 이고 external-refund 서킷 실패로 센다 — 환불 실행 · void 서킷과 나뉜다")
    void externalRefundServerErrorsAreUnavailable(int status, String code) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(failure(code));

        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unavailable("SERVER_ERROR"));
        assertThat(circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(CIRCUIT).getMetrics().getNumberOfFailedCalls()).as("환불 실행 서킷과 나뉜다").isZero();
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).as("void 서킷과 나뉜다").isZero();
    }

    @Test
    @DisplayName("external-refund 의 read timeout 은 UNAVAILABLE 이다 — 같은 클라이언트(paymentCancelClient) 타임아웃을 쓴다")
    void externalRefundTimeoutIsUnavailable() {
        DELAY_MS.set(1_200);

        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unavailable("TRANSPORT_FAILURE"));
        assertThat(REQUESTS).hasSize(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    @DisplayName("external-refund 서킷이 열려 있으면 부르지 않고 UNAVAILABLE 이다 — void 서킷이 열려 있어도 external-refund 는 부른다")
    void externalRefundCircuitOpenSkipsTransport() {
        circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).transitionToOpenState();

        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unavailable("CIRCUIT_OPEN"));
        assertThat(REQUESTS).isEmpty();

        circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).reset();
        circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).transitionToOpenState();
        RESPONSE_BODY.set(externalRefundBody("RECORDED", "PG_VERIFIED", "PG"));
        assertThat(recordExternalRefund().isRefundConfirmed()).isTrue();
        assertThat(REQUESTS).hasSize(1);
    }

    @Test
    @DisplayName("external-refund 서킷은 연속 3회 실패에 60초 열리고(반열림 시험 1회) 4xx 는 세지 않는다 — yml 바인딩 결과를 본다")
    void externalRefundCircuitOpensAfterThreeConsecutiveFailures() {
        CircuitBreakerConfig config = circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).getCircuitBreakerConfig();
        assertThat(environment.getProperty("resilience4j.circuitbreaker.instances." + EXTERNAL_REFUND_CIRCUIT + ".base-config")).isEqualTo("default");
        assertThat(config.getSlidingWindowSize()).isEqualTo(3);
        assertThat(config.getMinimumNumberOfCalls()).isEqualTo(3);
        assertThat(config.getFailureRateThreshold()).isEqualTo(100f);
        assertThat(config.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(1);
        assertThat(config.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(Duration.ofSeconds(60).toMillis());

        RESPONSE_STATUS.set(409);
        RESPONSE_BODY.set(failure("PAYMENT_019"));
        for (int call = 0; call < 3; call++) {
            recordExternalRefund();
        }
        assertThat(circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).getState()).as("4xx 는 세지 않는다").isEqualTo(CircuitBreaker.State.CLOSED);

        RESPONSE_STATUS.set(503);
        RESPONSE_BODY.set(failure("X"));
        recordExternalRefund();
        recordExternalRefund();
        assertThat(circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).getState()).as("2회로는 열리지 않는다").isEqualTo(CircuitBreaker.State.CLOSED);
        recordExternalRefund();
        assertThat(circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int sent = REQUESTS.size();
        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unavailable("CIRCUIT_OPEN"));
        assertThat(REQUESTS).hasSize(sent);
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getState()).as("void 서킷은 그대로").isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(circuitBreakerRegistry.circuitBreaker(CIRCUIT).getState()).as("환불 실행 서킷은 그대로").isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @ParameterizedTest
    @MethodSource("externalRefundContractViolations")
    @DisplayName("external-refund 200 인데 계약과 다르면(다른 결제 · 다른 클레임 · 모르는 outcome · payment Info 팩터리에 없는 이유 · 경로 조합 · 실패 봉투 · 본문 없음) 확정하지 않고 UNAVAILABLE 이다")
    void externalRefundContractViolationIsUnavailable(String body) {
        RESPONSE_BODY.set(body);

        PaymentExternalRefundQueryResult result = recordExternalRefund();

        assertThat(result).isEqualTo(PaymentExternalRefundQueryResult.unavailable("CONTRACT_VIOLATION"));
        assertThat(result.isRefundConfirmed()).isFalse();
    }

    static Stream<String> externalRefundContractViolations() {
        String recorded = externalRefundBody("RECORDED", "PG_VERIFIED", "PG");
        String alreadyRefunded = externalRefundBody("ALREADY_REFUNDED", "CLAIM_REFUND_SUCCEEDED", null);
        String unconfirmed = externalRefundBody("UNCONFIRMED", "OTHER_CANCEL_PENDING", null);
        return Stream.of(
            recorded.replace("\"paymentId\":\"4611686018427387906\"", "\"paymentId\":\"4611686018427387907\""),
            recorded.replace("\"claimId\":\"4611686018427387999\"", "\"claimId\":\"4611686018427387998\""),
            recorded.replace("\"claimId\":\"4611686018427387999\",", ""),
            alreadyRefunded.replace("\"claimId\":\"4611686018427387999\"", "\"claimId\":\"4611686018427387998\""),
            alreadyRefunded.replace("\"paymentId\":\"4611686018427387906\"", "\"paymentId\":\"4611686018427387907\""),
            unconfirmed.replace("\"paymentId\":\"4611686018427387906\"", "\"paymentId\":\"4611686018427387907\""),
            recorded.replace("\"outcome\":\"RECORDED\"", "\"outcome\":\"recorded\""),
            recorded.replace("\"outcome\":\"RECORDED\"", "\"outcome\":\"RECORDED \""),
            recorded.replace("\"outcome\":\"RECORDED\"", "\"outcome\":\"EXTERNAL_PG_REFUNDED\""),
            recorded.replace("\"outcome\":\"RECORDED\",", ""),
            recorded.replace("\"channel\":\"PG\"", "\"channel\":null"),
            recorded.replace("\"channel\":\"PG\",", ""),
            recorded.replace("\"channel\":\"PG\"", "\"channel\":\"pg\""),
            recorded.replace("\"channel\":\"PG\"", "\"channel\":\"EXTERNAL_PG_REFUNDED\""),
            // 대조 없는 기록은 결제사 밖 환불 + pgReconciled false 뿐이다 (#879)
            externalRefundBody("RECORDED", "UNRECONCILED_EVIDENCE", "OFF_PG"),
            externalRefundBody("RECORDED", "UNRECONCILED_EVIDENCE", "OFF_PG", null),
            externalRefundBody("RECORDED", "UNRECONCILED_EVIDENCE", "OFF_PG", true),
            externalRefundBody("RECORDED", "UNRECONCILED_EVIDENCE", "PG", false),
            externalRefundBody("RECORDED", "CLAIM_ALREADY_RECORDED", "PG", false),
            externalRefundBody("RECORDED", "PG_VERIFIED", "OFF_PG", false),
            // RECORDED 의 이유는 위 하나와 PG_VERIFIED · CLAIM_ALREADY_RECORDED 뿐이다(payment PaymentCancelExternalRefundInfo.recorded)
            externalRefundBody("RECORDED", "attacker\\r\\nFORGED_LINE", "PG"),
            externalRefundBody("RECORDED", null, "PG"),
            externalRefundBody("RECORDED", "", "PG"),
            externalRefundBody("RECORDED", "CLAIM_REFUND_SUCCEEDED", "PG"),
            externalRefundBody("RECORDED", "OTHER_CANCEL_PENDING", "OFF_PG"),
            externalRefundBody("RECORDED", "pg_verified", "PG"),
            // ALREADY_REFUNDED 는 이유 CLAIM_REFUND_SUCCEEDED · 경로 null 뿐이다(payment PaymentCancelExternalRefundInfo.alreadyRefunded)
            externalRefundBody("ALREADY_REFUNDED", "CLAIM_REFUND_SUCCEEDED", "PG"),
            externalRefundBody("ALREADY_REFUNDED", "CLAIM_REFUND_SUCCEEDED", "OFF_PG"),
            externalRefundBody("ALREADY_REFUNDED", "PG_VERIFIED", null),
            externalRefundBody("ALREADY_REFUNDED", null, null),
            alreadyRefunded.replace("\"reason\":\"CLAIM_REFUND_SUCCEEDED\",", ""),
            recorded.replace("\"success\":true", "\"success\":false"),
            "{\"dataHeader\":{\"success\":true},\"dataBody\":null}",
            "null");
    }

    @Test
    @DisplayName("external-refund 200 의 본문이 JSON 이 아니면 확정하지 않는다(UNAVAILABLE · CONTRACT_VIOLATION)")
    void externalRefundUndecodableBodyIsUnavailable() {
        RESPONSE_BODY.set("not-json");

        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unavailable("CONTRACT_VIOLATION"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("external-refund 의 분류 표에 없는 미확정 이유는 결제 기록 이상이고 error 로그다 — 표에 있는 이유는 warn 이다")
    void externalRefundUnclassifiedReasonLogsError(CapturedOutput output) {
        RESPONSE_BODY.set(externalRefundBody("UNCONFIRMED", "FUTURE_REASON", null));
        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, "FUTURE_REASON"));

        RESPONSE_BODY.set(externalRefundBody("UNCONFIRMED", "OTHER_CANCEL_PENDING", null));
        assertThat(recordExternalRefund())
            .isEqualTo(PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.OTHER_REFUND_IN_PROGRESS, "OTHER_CANCEL_PENDING"));

        List<String> unclassified = output.getAll().lines().filter(line -> line.contains("unclassified unconfirmed reason")).toList();
        assertThat(unclassified).singleElement().asString().contains("ERROR", "reason=FUTURE_REASON").doesNotContain("WARN");
        List<String> classified = output.getAll().lines().filter(line -> line.contains("did not record external refund")).toList();
        assertThat(classified).singleElement().asString().contains("WARN", "group=OTHER_REFUND_IN_PROGRESS", "reason=OTHER_CANCEL_PENDING").doesNotContain("ERROR");
    }

    @Test
    @DisplayName("external-refund 원격 호출이 Feign 이 아닌 RuntimeException(서비스 토큰 발급 실패 등)을 던지면 분류하지 않고 그대로 던진다 — 호출자는 확정하지 않는다")
    void externalRefundNonFeignExceptionPropagates() {
        PaymentCancelClient client = mock(PaymentCancelClient.class);
        IllegalStateException tokenFailure = new IllegalStateException("service token issue failed");
        when(client.recordExternalRefund(anyLong(), anyLong(), any())).thenThrow(tokenFailure);
        JsonMapper json = JsonMapper.builder().build();
        PaymentCancelPort adapter = new PaymentCancelClientAdapter(client,
            new PaymentCancelInternalResponseSupport(CircuitBreakerRegistry.ofDefaults(), json),
            new PaymentCancelVoidInternalResponseSupport(CircuitBreakerRegistry.ofDefaults(), json),
            new PaymentExternalRefundInternalResponseSupport(CircuitBreakerRegistry.ofDefaults(), json));

        assertThatThrownBy(() -> adapter.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ManualRefundChannel.PG, null))
            .isSameAs(tokenFailure);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("external-refund 판정 이유는 코드 모양일 때만 싣고 로그에 남긴다 — 위조 줄바꿈 · 원격 메시지 · 주문 아이디는 남지 않고, 빈 이유는 UNSPECIFIED 다")
    void externalRefundReasonIsSanitized(CapturedOutput output) {
        RESPONSE_BODY.set(externalRefundBody("UNCONFIRMED", "attacker\\r\\nFORGED_LINE", null));
        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, "UNRECOGNIZED"));

        RESPONSE_BODY.set(externalRefundBody("UNCONFIRMED", "", null));
        assertThat(recordExternalRefund()).isEqualTo(PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, "UNSPECIFIED"));

        RESPONSE_STATUS.set(409);
        RESPONSE_BODY.set(failure("PAYMENT_019"));
        recordExternalRefund();
        assertThat(output.getAll()).contains("reason=UNRECOGNIZED", "resultCode=PAYMENT_019")
            .doesNotContain("FORGED_LINE", "RAW_REMOTE_MESSAGE", Long.toString(ORDER_ID));
    }

    @Test
    @DisplayName("external-refund 는 양수가 아닌 결제 · 주문 · 클레임 아이디 · 0원 · 경로 없음이면 부르지 않는다")
    void externalRefundRejectsInvalidArguments() {
        ManualRefundChannel pg = ManualRefundChannel.PG;
        assertThatThrownBy(() -> paymentCancelPort.recordExternalRefund(0, ORDER_ID, CLAIM_ID, AMOUNT, pg, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.recordExternalRefund(PAYMENT_ID, 0, CLAIM_ID, AMOUNT, pg, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, 0, AMOUNT, pg, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, Money.zero(CurrencyCode.KRW), pg, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, null, pg, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> paymentCancelPort.recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, null, null)).isInstanceOf(NullPointerException.class);
        assertThat(REQUESTS).isEmpty();
    }

    // ---- 수동 무환불 봉인(manual-no-refund, #795 · manual-no-refund-seal.md "order 연결 계약") ----

    private static final long ACTOR_ID = 4611686018427388001L;
    /** 로그 · 예외에 남으면 안 되는 메모 표식. */
    private static final String MEMO = "MEMO_MARKER_7f3a 결제사 화면에서 환불 없음 확인";

    private PaymentManualNoRefundQueryResult sealManually(String memo) {
        return paymentCancelPort.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ACTOR_ID, ManualNoRefundSource.PG_CONSOLE, memo);
    }

    private PaymentManualNoRefundQueryResult sealManually() {
        return sealManually(MEMO);
    }

    private static String manualConfirmedBody() {
        return voidBody("NO_REFUND_CONFIRMED", "MANUAL_CONFIRMATION", "true");
    }

    @Test
    @DisplayName("manual-no-refund — POST .../cancellations/{claimId}/manual-no-refund 에 서비스 토큰 · {orderId, amount, currency, actorId, source, memo} 를 싣고 "
        + "멱등 키 헤더는 싣지 않는다. 봉인된 MANUAL_CONFIRMATION 확정은 CONFIRMED 다")
    void manualRequestContract() {
        RESPONSE_BODY.set(manualConfirmedBody());

        assertThat(sealManually()).isEqualTo(PaymentManualNoRefundQueryResult.confirmed("MANUAL_CONFIRMATION"));

        assertThat(REQUESTS).containsExactly("POST /internal/v1/payments/" + PAYMENT_ID + "/cancellations/" + CLAIM_ID + "/manual-no-refund");
        assertThat(KEYS).as("멱등 키 헤더가 없다 — 경로의 claimId 가 키다").containsExactly(List.of());
        JsonNode body = JsonMapper.builder().build().readTree(BODIES.getFirst());
        assertThat(body.path("orderId").asLong()).isEqualTo(ORDER_ID);
        assertThat(body.path("amount").asLong()).isEqualTo(28_000);
        assertThat(body.path("currency").asString()).isEqualTo("KRW");
        assertThat(body.path("actorId").asLong()).isEqualTo(ACTOR_ID);
        assertThat(body.path("source").asString()).isEqualTo("PG_CONSOLE");
        assertThat(body.path("memo").asString()).isEqualTo(MEMO);
        assertThat(body.properties()).extracting(java.util.Map.Entry::getKey)
            .as("payment PaymentManualNoRefundRequest 와 같은 칸만 싣는다 — 아이디는 경로에만").containsExactlyInAnyOrder(
                "orderId", "amount", "currency", "actorId", "source", "memo");
        assertThat(AUTHORIZATIONS).singleElement().satisfies(values -> {
            Jwt token = InternalTokenDecoderFactory.create(TestServiceTokens.properties("payment-service"), Clock.systemUTC())
                .decode(values.getFirst().substring("Bearer ".length()));
            assertThat(token.getAudience()).containsExactly("payment-service");
            assertThat(token.getClaimAsString("iss")).isEqualTo("order-service");
        });
    }

    @Test
    @DisplayName("manual-no-refund 의 200자 경계 메모는 다듬지 않고 그대로 나간다 — 앞뒤 공백 · 연속 공백 · 따옴표 · 역슬래시 · 한글을 바꾸지 않는다")
    void manualMemoIsSentVerbatim() {
        String head = "  확인 \"PG\" \\ 콘솔  ";
        String memo = head + "가".repeat(200 - head.length() - 1) + " ";
        assertThat(memo).hasSize(200);
        RESPONSE_BODY.set(manualConfirmedBody());

        assertThat(sealManually(memo).isConfirmed()).isTrue();

        JsonNode body = JsonMapper.builder().build().readTree(BODIES.getFirst());
        assertThat(body.path("memo").asString()).isEqualTo(memo);
        assertThat(body.path("memo").asString().getBytes(StandardCharsets.UTF_8)).isEqualTo(memo.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("manual-no-refund 요청 DTO 의 toString 에는 메모 · 행위자가 없다")
    void manualRequestToStringHidesMemoAndActor() {
        PaymentManualNoRefundInternalRequest request = new PaymentManualNoRefundInternalRequest(ORDER_ID, 28_000, CurrencyCode.KRW, ACTOR_ID, "PG_CONSOLE", MEMO);

        assertThat(request.toString()).contains(Long.toString(ORDER_ID), "28000", "KRW", "PG_CONSOLE")
            .doesNotContain("MEMO_MARKER_7f3a", MEMO, Long.toString(ACTOR_ID), "memo", "actorId");
    }

    @ParameterizedTest(name = "{0} · {1} · sealed={2} → {3} {4} ({5}) paymentSealed={6}")
    @CsvSource({
        "NO_REFUND_CONFIRMED, MANUAL_CONFIRMATION, true, CONFIRMED, , MANUAL_CONFIRMATION, true",
        "REFUNDED, CLAIM_REFUND_SUCCEEDED, false, REFUNDED, , CLAIM_REFUND_SUCCEEDED, ",
        "REFUNDED, CLAIM_REFUNDED_EXTERNALLY, true, REFUNDED, , CLAIM_REFUNDED_EXTERNALLY, ",
        "UNCONFIRMED, CLAIM_REFUND_PENDING, false, UNCONFIRMED, REFUND_IN_PROGRESS, CLAIM_REFUND_PENDING, false",
        "UNCONFIRMED, REJECTION_SETTLING, true, UNCONFIRMED, REFUND_IN_PROGRESS, REJECTION_SETTLING, true",
        "UNCONFIRMED, OTHER_CANCEL_PENDING, false, UNCONFIRMED, REFUND_IN_PROGRESS, OTHER_CANCEL_PENDING, false",
        "UNCONFIRMED, OTHER_CANCEL_PENDING, true, UNCONFIRMED, REFUND_IN_PROGRESS, OTHER_CANCEL_PENDING, true",
        "UNCONFIRMED, OTHER_CANCEL_SETTLING, false, UNCONFIRMED, REFUND_IN_PROGRESS, OTHER_CANCEL_SETTLING, false",
        "UNCONFIRMED, PG_CHECK_SUPPORTED, false, UNCONFIRMED, PG_VERIFIABLE, PG_CHECK_SUPPORTED, false",
        "UNCONFIRMED, LOCAL_LEDGER_MISMATCH, false, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, LOCAL_LEDGER_MISMATCH, false",
        "UNCONFIRMED, RETAINED_SHORT, true, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, RETAINED_SHORT, true",
        "UNCONFIRMED, AUTO_CANCEL_UNRESOLVED, true, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, AUTO_CANCEL_UNRESOLVED, true",
        "UNCONFIRMED, PAYMENT_STATE_UNSUPPORTED, false, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, PAYMENT_STATE_UNSUPPORTED, false",
        "UNCONFIRMED, CLAIM_STATE_UNSUPPORTED, false, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, CLAIM_STATE_UNSUPPORTED, false",
        "UNCONFIRMED, PG_CHECK_UNSUPPORTED, false, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, PG_CHECK_UNSUPPORTED, false",
        "UNCONFIRMED, PG_UNAVAILABLE, false, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, PG_UNAVAILABLE, false",
        "UNCONFIRMED, MANUAL_CONFIRMATION, true, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, MANUAL_CONFIRMATION, true",
        "UNCONFIRMED, FUTURE_REASON, false, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, FUTURE_REASON, false",
        "UNCONFIRMED, , false, UNCONFIRMED, PAYMENT_RECORD_ANOMALY, UNSPECIFIED, false",
        "UNCONFIRMED, OTHER_CANCEL_PENDING, null, UNCONFIRMED, REFUND_IN_PROGRESS, OTHER_CANCEL_PENDING, "
    })
    @DisplayName("manual-no-refund 판정은 outcome 을 옮기고 미확정 이유는 안내 묶음으로 묶는다 — 표 밖 이유(PG 전용 이유 · 모르는 · 빈 이유)는 결제 기록 이상이다. "
        + "미확정은 응답의 sealed 를 paymentSealed 로 그대로 옮기고(확정은 true, 환불됨은 null) 한 번만 보낸다")
    void manualOutcomes(
        String outcome, String reason, String sealed,
        PaymentManualNoRefundQueryResult.Outcome expected, PaymentManualNoRefundQueryResult.UnconfirmedReason expectedGroup, String expectedReason,
        Boolean expectedSealed
    ) {
        RESPONSE_BODY.set(voidBody(outcome, reason == null ? "" : reason, sealed));

        PaymentManualNoRefundQueryResult result = sealManually();

        assertThat(result).isEqualTo(new PaymentManualNoRefundQueryResult(expected, expectedGroup, expectedReason, expectedSealed));
        assertThat(result.isConfirmed()).isEqualTo(expected == PaymentManualNoRefundQueryResult.Outcome.CONFIRMED);
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest(name = "sealed={1}")
    @MethodSource("manualReasonlessUnconfirmedBodies")
    @DisplayName("manual-no-refund 200 UNCONFIRMED 의 이유가 null 이거나 reason 키가 없으면 결제 기록 이상(UNSPECIFIED)이다 — sealed 는 그대로 옮기고 error 로그다")
    @ExtendWith(OutputCaptureExtension.class)
    void manualReasonlessUnconfirmedIsRecordAnomaly(String body, Boolean sealed, CapturedOutput output) {
        RESPONSE_BODY.set(body);

        assertThat(sealManually()).isEqualTo(
            PaymentManualNoRefundQueryResult.unconfirmed(PaymentManualNoRefundQueryResult.UnconfirmedReason.PAYMENT_RECORD_ANOMALY, "UNSPECIFIED", sealed));
        assertThat(output.getAll().lines().filter(line -> line.contains("unclassified unconfirmed reason")).toList())
            .singleElement().asString().contains("ERROR", "reason=UNSPECIFIED");
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> manualReasonlessUnconfirmedBodies() {
        String sealedBody = voidBody("UNCONFIRMED", "OTHER_CANCEL_PENDING", "true");
        String unsealedBody = voidBody("UNCONFIRMED", "OTHER_CANCEL_PENDING", "false");
        return Stream.of(
            org.junit.jupiter.params.provider.Arguments.of(sealedBody.replace("\"reason\":\"OTHER_CANCEL_PENDING\"", "\"reason\":null"), true),
            org.junit.jupiter.params.provider.Arguments.of(sealedBody.replace("\"reason\":\"OTHER_CANCEL_PENDING\",", ""), true),
            org.junit.jupiter.params.provider.Arguments.of(unsealedBody.replace("\"reason\":\"OTHER_CANCEL_PENDING\"", "\"reason\":null"), false),
            org.junit.jupiter.params.provider.Arguments.of(unsealedBody.replace("\"reason\":\"OTHER_CANCEL_PENDING\",", ""), false),
            org.junit.jupiter.params.provider.Arguments.of(
                unsealedBody.replace("\"reason\":\"OTHER_CANCEL_PENDING\",", "").replace("\"sealed\":false,", ""), null));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"UNCONFIRMED", "REFUNDED"})
    @DisplayName("manual-no-refund 의 원격 이유가 코드 모양이 아니면(소문자 · 숫자 시작 · 41자 · 한글 · 줄바꿈 · 공백) UNRECOGNIZED 로 바꿔 싣는다 — 결과 생성자 예외가 새지 않는다")
    void manualRemoteReasonNeverBreaksResult(String outcome) {
        List<String> malformedReasons = List.of("other_cancel_pending", "1REASON", "A".repeat(41), "환불 없음", "attacker\\r\\nFORGED_LINE", "WITH SPACE",
            " OTHER_CANCEL_PENDING");
        for (String malformed : malformedReasons) {
            REQUESTS.clear();
            RESPONSE_BODY.set(voidBody(outcome, malformed, "false"));

            PaymentManualNoRefundQueryResult result = sealManually();

            assertThat(result.reasonCode()).as(malformed).isEqualTo("UNRECOGNIZED");
            assertThat(result.outcome()).as(malformed).isEqualTo(PaymentManualNoRefundQueryResult.Outcome.valueOf(outcome));
            assertThat(REQUESTS).hasSize(1);
        }
        RESPONSE_BODY.set(voidBody(outcome, "A".repeat(40), "false"));
        assertThat(sealManually().reasonCode()).as("40자 코드 모양은 그대로 싣는다").isEqualTo("A".repeat(40));
    }

    @ParameterizedTest(name = "{0} {1} → UNCONFIRMED · {2}")
    @CsvSource({
        "409, PAYMENT_012, REFUND_IN_PROGRESS",
        "409, PAYMENT_019, EVIDENCE_CONFLICT",
        "400, PAYMENT_100, REQUEST_REJECTED",
        "400, PAYMENT_101, REQUEST_REJECTED",
        "400, PAYMENT_112, REQUEST_REJECTED",
        "400, PAYMENT_128, REQUEST_REJECTED",
        "400, PAYMENT_129, REQUEST_REJECTED",
        "400, PAYMENT_130, REQUEST_REJECTED",
        "400, PAYMENT_199, REQUEST_REJECTED",
        "404, PAYMENT_001, PAYMENT_RECORD_ANOMALY",
        "409, PAYMENT_017, PAYMENT_RECORD_ANOMALY",
        "400, PAYMENT_008, PAYMENT_RECORD_ANOMALY",
        "409, PAYMENT_130, PAYMENT_RECORD_ANOMALY",
        "422, PAYMENT_115, PAYMENT_RECORD_ANOMALY",
        "409, PAYMENT_099, PAYMENT_RECORD_ANOMALY"
    })
    @DisplayName("manual-no-refund 의 PAYMENT_* 4xx 는 UNCONFIRMED 이고 사유는 그 코드다 — 012 는 환불 진행 중, 019 는 근거 충돌, 400 검증 코드(100 · 1xx)는 요청 거절, "
        + "나머지는 결제 기록 이상. 봉인 여부(paymentSealed)는 모른다(null). 서킷 실패로 세지 않는다")
    void manualPaymentClientErrorsAreUnconfirmed(int status, String code, PaymentManualNoRefundQueryResult.UnconfirmedReason expectedGroup) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(failure(code));

        PaymentManualNoRefundQueryResult result = sealManually();

        assertThat(result).isEqualTo(PaymentManualNoRefundQueryResult.unconfirmed(expectedGroup, code));
        assertThat(result.paymentSealed()).isNull();
        assertThat(REQUESTS).hasSize(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @ParameterizedTest(name = "{0} {1} → UNAVAILABLE")
    @MethodSource("voidUnclassifiedClientErrors")
    @DisplayName("manual-no-refund 의 PAYMENT_ 코드 없는 4xx(401 · 403 · 봉투 없는 404 · 다른 도메인 코드 · 408 · 429)는 결과를 받지 못한 UNAVAILABLE 이다 — void 와 같은 표")
    void manualUnclassifiedClientErrorsAreUnavailable(int status, String body) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(body);

        assertThat(sealManually()).isEqualTo(PaymentManualNoRefundQueryResult.unavailable("CLIENT_ERROR"));
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest(name = "{0} {1} → UNAVAILABLE")
    @CsvSource({"500, X", "502, X", "503, PAYMENT_018"})
    @DisplayName("manual-no-refund 의 5xx 는 UNAVAILABLE 이고 void 와 같은 서킷(payment-cancellation-void) 실패로 센다 — 환불 실행 · external-refund 서킷과 나뉜다")
    void manualServerErrorsAreUnavailable(int status, String code) {
        RESPONSE_STATUS.set(status);
        RESPONSE_BODY.set(failure(code));

        assertThat(sealManually()).isEqualTo(PaymentManualNoRefundQueryResult.unavailable("SERVER_ERROR"));
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(CIRCUIT).getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    @DisplayName("manual-no-refund 의 read timeout 은 UNAVAILABLE 이다 — payment 에는 봉인됐을 수 있다(같은 근거로 다시 부른다)")
    void manualTimeoutIsUnavailable() {
        DELAY_MS.set(1_200);

        assertThat(sealManually()).isEqualTo(PaymentManualNoRefundQueryResult.unavailable("TRANSPORT_FAILURE"));
        assertThat(REQUESTS).hasSize(1);
        assertThat(circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("manual-no-refund 의 연결 거부(전송 실패)는 UNAVAILABLE · TRANSPORT_FAILURE 이고 서킷 실패로 센다 — payment 에 닿지 않았어도 결과를 모른다고 본다")
    void manualConnectionRefusedIsUnavailable() {
        PaymentCancelClient client = mock(PaymentCancelClient.class);
        Request request = Request.create(Request.HttpMethod.POST,
            "http://payment-service/internal/v1/payments/" + PAYMENT_ID + "/cancellations/" + CLAIM_ID + "/manual-no-refund", Map.of(), null, StandardCharsets.UTF_8, null);
        when(client.sealManualNoRefund(anyLong(), anyLong(), any())).thenThrow(new RetryableException(-1, "Connection refused executing POST",
            Request.HttpMethod.POST, new ConnectException("Connection refused"), (Long) null, request));
        JsonMapper json = JsonMapper.builder().build();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        PaymentCancelPort adapter = new PaymentCancelClientAdapter(client,
            new PaymentCancelInternalResponseSupport(registry, json),
            new PaymentCancelVoidInternalResponseSupport(registry, json),
            new PaymentExternalRefundInternalResponseSupport(registry, json));

        PaymentManualNoRefundQueryResult result =
            adapter.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ACTOR_ID, ManualNoRefundSource.PG_CONSOLE, MEMO);

        assertThat(result).isEqualTo(PaymentManualNoRefundQueryResult.unavailable("TRANSPORT_FAILURE"));
        assertThat(result.paymentSealed()).isNull();
        assertThat(registry.circuitBreaker(VOID_CIRCUIT).getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("manual-no-refund 의 빈 200 본문은 확정하지 않고 UNAVAILABLE · CONTRACT_VIOLATION 이다")
    void manualEmptySuccessBodyIsUnavailable() {
        RESPONSE_BODY.set("");

        PaymentManualNoRefundQueryResult result = sealManually();

        assertThat(result).isEqualTo(PaymentManualNoRefundQueryResult.unavailable("CONTRACT_VIOLATION"));
        assertThat(result.isConfirmed()).isFalse();
        assertThat(REQUESTS).hasSize(1);
    }

    @Test
    @DisplayName("void 서킷이 열려 있으면 manual-no-refund 도 부르지 않고 UNAVAILABLE 이다 — 서킷 인스턴스를 공유한다")
    void manualSharesVoidCircuit() {
        circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).transitionToOpenState();

        assertThat(sealManually()).isEqualTo(PaymentManualNoRefundQueryResult.unavailable("CIRCUIT_OPEN"));
        assertThat(REQUESTS).isEmpty();

        circuitBreakerRegistry.circuitBreaker(VOID_CIRCUIT).reset();
        circuitBreakerRegistry.circuitBreaker(CIRCUIT).transitionToOpenState();
        circuitBreakerRegistry.circuitBreaker(EXTERNAL_REFUND_CIRCUIT).transitionToOpenState();
        RESPONSE_BODY.set(manualConfirmedBody());
        assertThat(sealManually().isConfirmed()).as("환불 실행 · external-refund 서킷과는 나뉜다").isTrue();
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest
    @MethodSource("manualContractViolations")
    @DisplayName("manual-no-refund 200 인데 확정 모양이 계약과 다르면(MANUAL_CONFIRMATION 아닌 이유 · 봉인 아님 · 다른 결제 · 다른 클레임 · 모르는 outcome · 실패 봉투 · 본문 없음) "
        + "확정하지 않고 UNAVAILABLE 이다")
    void manualContractViolationIsUnavailable(String body) {
        RESPONSE_BODY.set(body);

        PaymentManualNoRefundQueryResult result = sealManually();

        assertThat(result).isEqualTo(PaymentManualNoRefundQueryResult.unavailable("CONTRACT_VIOLATION"));
        assertThat(result.isConfirmed()).isFalse();
    }

    static Stream<String> manualContractViolations() {
        String valid = manualConfirmedBody();
        return Stream.of(
            // 확정 이유는 MANUAL_CONFIRMATION 뿐이다 — 자동 판정 이유의 확정은 수동 근거 행을 보증하지 않는다
            voidBody("NO_REFUND_CONFIRMED", "CLAIM_NEVER_REQUESTED", "true"),
            voidBody("NO_REFUND_CONFIRMED", "PG_REJECTED", "true"),
            voidBody("NO_REFUND_CONFIRMED", "manual_confirmation", "true"),
            voidBody("NO_REFUND_CONFIRMED", "MANUAL_CONFIRMATION ", "true"),
            voidBody("NO_REFUND_CONFIRMED", "", "true"),
            valid.replace("\"reason\":\"MANUAL_CONFIRMATION\",", ""),
            valid.replace("\"reason\":\"MANUAL_CONFIRMATION\"", "\"reason\":null"),
            valid.replace("\"sealed\":true", "\"sealed\":false"),
            valid.replace("\"sealed\":true", "\"sealed\":null"),
            valid.replace("\"sealed\":true,", ""),
            valid.replace("\"paymentId\":\"4611686018427387906\"", "\"paymentId\":\"4611686018427387907\""),
            valid.replace("\"claimId\":\"4611686018427387999\"", "\"claimId\":\"4611686018427387998\""),
            valid.replace("\"claimId\":\"4611686018427387999\",", ""),
            valid.replace("\"outcome\":\"NO_REFUND_CONFIRMED\"", "\"outcome\":\"no_refund_confirmed\""),
            valid.replace("\"outcome\":\"NO_REFUND_CONFIRMED\"", "\"outcome\":\"CONFIRMED\""),
            valid.replace("\"outcome\":\"NO_REFUND_CONFIRMED\",", ""),
            voidBody("UNCONFIRMED", "OTHER_CANCEL_PENDING", "false").replace("\"paymentId\":\"4611686018427387906\"", "\"paymentId\":\"1\""),
            valid.replace("\"success\":true", "\"success\":false"),
            "{\"dataHeader\":{\"success\":true},\"dataBody\":null}",
            "null");
    }

    @Test
    @DisplayName("manual-no-refund 200 의 본문이 JSON 이 아니면 확정하지 않는다(UNAVAILABLE · CONTRACT_VIOLATION)")
    void manualUndecodableBodyIsUnavailable() {
        RESPONSE_BODY.set("not-json");

        assertThat(sealManually()).isEqualTo(PaymentManualNoRefundQueryResult.unavailable("CONTRACT_VIOLATION"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("manual-no-refund 로그에는 메모 · 행위자 · 원격 메시지 · 위조 줄바꿈이 남지 않는다 — 확정 · 미확정 · 근거 충돌 · 계약 위반 · 장애 모두")
    void manualLogsNeverContainMemoOrActor(CapturedOutput output) {
        RESPONSE_BODY.set(manualConfirmedBody());
        sealManually();
        RESPONSE_BODY.set(voidBody("UNCONFIRMED", "attacker\\r\\nFORGED_LINE", "false"));
        assertThat(sealManually())
            .isEqualTo(PaymentManualNoRefundQueryResult.unconfirmed(PaymentManualNoRefundQueryResult.UnconfirmedReason.PAYMENT_RECORD_ANOMALY, "UNRECOGNIZED", false));
        RESPONSE_BODY.set(voidBody("UNCONFIRMED", "OTHER_CANCEL_PENDING", "false"));
        sealManually();
        RESPONSE_BODY.set(voidBody("NO_REFUND_CONFIRMED", "PG_REJECTED", "true"));
        sealManually();
        RESPONSE_STATUS.set(409);
        RESPONSE_BODY.set(failure("PAYMENT_019"));
        sealManually();
        RESPONSE_STATUS.set(400);
        RESPONSE_BODY.set(failure("PAYMENT_130"));
        sealManually();
        RESPONSE_STATUS.set(503);
        RESPONSE_BODY.set(failure("X"));
        sealManually();

        String logs = output.getAll();
        assertThat(logs).contains("sealed manual no-refund", "group=REFUND_IN_PROGRESS", "resultCode=PAYMENT_019", "group=EVIDENCE_CONFLICT",
            "resultCode=PAYMENT_130", "group=REQUEST_REJECTED", "manual no-refund response violates contract", "manual no-refund unavailable", "reason=UNRECOGNIZED");
        assertThat(logs).doesNotContain("MEMO_MARKER_7f3a", Long.toString(ACTOR_ID), Long.toString(ORDER_ID), "FORGED_LINE", "RAW_REMOTE_MESSAGE");
        assertThat(logs.lines().filter(line -> line.contains("rejected manual no-refund") && line.contains("PAYMENT_019")).toList())
            .singleElement().asString().contains("WARN").doesNotContain("ERROR");
        assertThat(logs.lines().filter(line -> line.contains("rejected manual no-refund") && line.contains("PAYMENT_130")).toList())
            .singleElement().asString().contains("ERROR");
    }

    @Test
    @DisplayName("manual-no-refund 원격 호출이 Feign 이 아닌 RuntimeException(서비스 토큰 발급 실패 등)을 던지면 분류하지 않고 그대로 던진다 — 호출자는 거절하지 않는다")
    void manualNonFeignExceptionPropagates() {
        PaymentCancelClient client = mock(PaymentCancelClient.class);
        IllegalStateException tokenFailure = new IllegalStateException("service token issue failed");
        when(client.sealManualNoRefund(anyLong(), anyLong(), any())).thenThrow(tokenFailure);
        JsonMapper json = JsonMapper.builder().build();
        PaymentCancelPort adapter = new PaymentCancelClientAdapter(client,
            new PaymentCancelInternalResponseSupport(CircuitBreakerRegistry.ofDefaults(), json),
            new PaymentCancelVoidInternalResponseSupport(CircuitBreakerRegistry.ofDefaults(), json),
            new PaymentExternalRefundInternalResponseSupport(CircuitBreakerRegistry.ofDefaults(), json));

        assertThatThrownBy(() -> adapter.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ACTOR_ID, ManualNoRefundSource.PG_CONSOLE, MEMO))
            .isSameAs(tokenFailure);
    }

    @Test
    @DisplayName("manual-no-refund 는 양수가 아닌 결제 · 주문 · 클레임 · 행위자 아이디 · 0원 · 금액 · 출처 · 메모 없음이면 부르지 않는다")
    void manualRejectsInvalidArguments() {
        ManualNoRefundSource pg = ManualNoRefundSource.PG_CONSOLE;
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefundManually(0, ORDER_ID, CLAIM_ID, AMOUNT, ACTOR_ID, pg, MEMO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefundManually(PAYMENT_ID, 0, CLAIM_ID, AMOUNT, ACTOR_ID, pg, MEMO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, 0, AMOUNT, ACTOR_ID, pg, MEMO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, 0, pg, MEMO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, Money.zero(CurrencyCode.KRW), ACTOR_ID, pg, MEMO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, null, ACTOR_ID, pg, MEMO))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ACTOR_ID, null, MEMO))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> paymentCancelPort.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, AMOUNT, ACTOR_ID, pg, null))
            .isInstanceOf(NullPointerException.class);
        assertThat(REQUESTS).isEmpty();
    }
}
