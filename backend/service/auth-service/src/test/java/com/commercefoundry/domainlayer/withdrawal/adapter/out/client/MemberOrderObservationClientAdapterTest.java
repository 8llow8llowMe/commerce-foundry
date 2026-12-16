package com.commercefoundry.domainlayer.withdrawal.adapter.out.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.MemberOrderObservationPort;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.ClaimStatusCount;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.OrderStatusCount;
import com.commercefoundry.domainlayer.withdrawal.domain.model.ObservedOrderStatus;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * order-service 회원 범위 주문 · 클레임 관측 어댑터를 실제 Feign 클라이언트 · 서비스 토큰 Capability · 서킷 · yml 설정으로 가짜 order-service(WireMock)에 붙여 본다
 * (#884 BE-3a). 컨텍스트는 test 프로파일(H2 · Redis 미접속)이라 Docker 없이 돈다. 경로 바인딩, 서비스 토큰 한 개, 모든 실패 → {@code AUTH_065}(503)를 재현한다.
 * 값은 모두 테스트 전용이다.
 */
@SpringBootTest
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class MemberOrderObservationClientAdapterTest {

    private static final long MEMBER_ID = 4_611_686_018_427_387_904L;
    private static final String PATH = "/internal/v1/members/" + MEMBER_ID + "/order-observation";
    private static final int READ_TIMEOUT_MILLIS = 1_000;
    private static final Instant OBSERVED_AT = Instant.parse("2026-12-01T03:30:00.123456Z");
    private static final String SUCCESS_HEADER = "\"dataHeader\":{\"success\":true,\"resultCode\":null,\"resultMessage\":null,\"fieldErrors\":null}";
    /** 응답 본문 원문이 로그에 남지 않는지 보려고 심는 표식. */
    private static final String MARKER = "MARKER_SHOULD_NOT_BE_LOGGED";

    /** 클래스 전체에서 한 번만 띄운다 — Spring 컨텍스트(캐시)가 처음 포트를 가리킨다. */
    static final WireMockServer ORDER = startedServer();

    @AfterAll
    static void stopServer() {
        ORDER.stop();
    }

    @DynamicPropertySource
    static void orderServiceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.memberOrderObservationClient.url", ORDER::baseUrl);
        registry.add("spring.cloud.openfeign.client.config.memberOrderObservationClient.read-timeout", () -> READ_TIMEOUT_MILLIS);
    }

    @Autowired
    private MemberOrderObservationPort memberOrderObservationPort;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void reset() {
        ORDER.resetAll();
        circuitBreaker().reset();
    }

    private static WireMockServer startedServer() {
        WireMockServer server = new WireMockServer(wireMockConfig().dynamicPort());
        server.start();
        return server;
    }

    private CircuitBreaker circuitBreaker() {
        return circuitBreakerRegistry.circuitBreaker("order-service");
    }

    private static void stub(int status, String body) {
        ORDER.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static String success(String body) {
        return "{" + SUCCESS_HEADER + ",\"dataBody\":" + body + "}";
    }

    private static String failure(String resultCode) {
        return "{\"dataHeader\":{\"success\":false,\"resultCode\":\"" + resultCode + "\",\"resultMessage\":\"" + MARKER + "\",\"fieldErrors\":null},\"dataBody\":null}";
    }

    private static String orderItem(String status, String count) {
        return "{\"status\":" + status + ",\"count\":" + count + "}";
    }

    /** 아는 12개 상태를 모두 담은 완결 목록 — PAID 1 건, 나머지 0 건. */
    private static List<String> completeOrderItems() {
        return new ArrayList<>(Arrays.stream(ObservedOrderStatus.values())
            .map(status -> orderItem("\"" + status.name() + "\"", status == ObservedOrderStatus.PAID ? "1" : "0"))
            .toList());
    }

    private static String observation(List<String> orderItems, String claimItems) {
        return """
            {"observedAt":"%s","orderStatusCounts":[%s],"claimStatusCounts":%s,"futureField":1}
            """.formatted(OBSERVED_AT, String.join(",", orderItems), claimItems);
    }

    private static String validObservation() {
        return observation(completeOrderItems(),
            "[{\"type\":\"CANCELLATION\",\"status\":\"REFUND_FAILED\",\"refundFailure\":\"WAITING\",\"count\":2},"
                + "{\"type\":\"RETURN\",\"status\":\"REQUESTED\",\"refundFailure\":null,\"count\":1,\"futureField\":\"x\"}]");
    }

    private void assertUnavailable() {
        assertThatThrownBy(() -> memberOrderObservationPort.observe(MEMBER_ID))
            .isInstanceOfSatisfying(WithdrawalException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE));
    }

    @Nested
    @DisplayName("Feign 바인딩 · 서비스 토큰")
    class Binding {

        @Test
        @DisplayName("200 — GET 경로에 회원 아이디를 싣고 봉투를 조회 결과로 바꾼다. 모르는 칸은 무시한다")
        void roundTrip() {
            stub(200, success(validObservation()));

            MemberOrderObservationQueryResult result = memberOrderObservationPort.observe(MEMBER_ID);

            assertThat(result.observedAt()).isEqualTo(OBSERVED_AT);
            assertThat(result.orderStatusCounts()).hasSize(ObservedOrderStatus.values().length)
                .contains(new OrderStatusCount("PAID", 1), new OrderStatusCount("DELIVERED", 0));
            assertThat(result.claimStatusCounts()).containsExactly(
                new ClaimStatusCount("CANCELLATION", "REFUND_FAILED", "WAITING", 2), new ClaimStatusCount("RETURN", "REQUESTED", null, 1));
            ORDER.verify(1, getRequestedFor(urlPathEqualTo(PATH)));
        }

        @Test
        @DisplayName("Authorization 은 서비스 토큰 하나다 — aud order-service · iss auth-service")
        void carriesSingleServiceToken() {
            stub(200, success(validObservation()));

            memberOrderObservationPort.observe(MEMBER_ID);

            List<LoggedRequest> requests = ORDER.findAll(getRequestedFor(urlPathEqualTo(PATH)));
            assertThat(requests).singleElement().satisfies(request -> {
                List<String> authorizations = request.getHeaders().getHeader("Authorization").values();
                assertThat(authorizations).singleElement().asString().startsWith("Bearer ");
                Jwt token = InternalTokenDecoderFactory.create(TestServiceTokens.properties("order-service"), Clock.systemUTC())
                    .decode(authorizations.getFirst().substring("Bearer ".length()));
                assertThat(token.getAudience()).containsExactly("order-service");
                assertThat(token.getClaimAsString("iss")).isEqualTo("auth-service");
            });
        }

        @Test
        @DisplayName("auth 가 모르는 주문 상태가 더 있어도 계약 위반이 아니다 — 판정이 막는 쪽으로 센다")
        void unknownExtraStatusAccepted() {
            List<String> items = completeOrderItems();
            items.add(orderItem("\"ON_HOLD\"", "1"));
            stub(200, success(observation(items, "[]")));

            assertThat(memberOrderObservationPort.observe(MEMBER_ID).orderStatusCounts()).contains(new OrderStatusCount("ON_HOLD", 1));
        }
    }

    @Nested
    @DisplayName("거절 · 장애 — 모두 AUTH_065")
    class Failures {

        @ParameterizedTest(name = "{0} {1}")
        @CsvSource({"401, SECURITY_007", "403, SECURITY_005", "400, ORDER_142", "404, COMMON_001"})
        @DisplayName("4xx — AUTH_065 이고 한 번만 부르며 서킷 실패로 세지 않는다. 로그에는 status · resultCode 만 남는다")
        void clientErrors(int status, String resultCode, CapturedOutput output) {
            stub(status, failure(resultCode));

            assertUnavailable();
            ORDER.verify(1, getRequestedFor(urlPathEqualTo(PATH)));
            assertThat(circuitBreaker().getMetrics().getNumberOfFailedCalls()).isZero();
            assertThat(output.getAll()).contains("order-service observation rejected. status=" + status + ", resultCode=" + resultCode).doesNotContain(MARKER);
        }

        @Test
        @DisplayName("본문을 읽지 못한 4xx · 코드 모양이 아닌 resultCode — 원문 대신 null · <unrecognized> 로 남긴다")
        void unreadableRejection(CapturedOutput output) {
            stub(400, "not json " + MARKER);
            assertUnavailable();
            stub(400, failure("bad\\r\\ncode"));
            assertUnavailable();

            assertThat(output.getAll()).contains("resultCode=null").contains("resultCode=<unrecognized>").doesNotContain(MARKER);
        }

        @Test
        @DisplayName("5xx(ORDER_071 관측 실패 포함) — AUTH_065 이고 서킷 실패로 센다")
        void serverError(CapturedOutput output) {
            stub(503, failure("ORDER_071"));

            assertUnavailable();
            assertThat(circuitBreaker().getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
            assertThat(output.getAll()).contains("order-service observation failed. status=503, resultCode=ORDER_071");
        }

        @Test
        @DisplayName("응답 타임아웃 — AUTH_065 이고 전송 실패로 남긴다")
        void timeout(CapturedOutput output) {
            // 클라이언트 타임아웃 뒤 완료되는 서버 요청 기록이 다음 테스트의 PATH 횟수에 섞이지 않게 회원을 나눈다
            long timeoutMemberId = MEMBER_ID + 1;
            ORDER.stubFor(get(urlPathEqualTo("/internal/v1/members/" + timeoutMemberId + "/order-observation"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                    .withBody(success(validObservation())).withFixedDelay(READ_TIMEOUT_MILLIS * 2)));

            assertThatThrownBy(() -> memberOrderObservationPort.observe(timeoutMemberId))
                .isInstanceOfSatisfying(WithdrawalException.class,
                    exception -> assertThat(exception.getErrorCode()).isEqualTo(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE));
            assertThat(output.getAll()).contains("order-service observation transport failure.");
        }

        @Test
        @DisplayName("서킷이 열려 있으면 부르지 않고 AUTH_065 다")
        void circuitOpen(CapturedOutput output) {
            stub(200, success(validObservation()));
            circuitBreaker().transitionToOpenState();

            assertUnavailable();
            ORDER.verify(0, getRequestedFor(urlPathEqualTo(PATH)));
            assertThat(output.getAll()).contains("order-service observation circuit open.");
        }
    }

    @Nested
    @DisplayName("봉투 · 응답 계약 위반 — AUTH_065")
    class ContractViolations {

        @Test
        @DisplayName("200 실패 봉투 · 본문 없음 · 헤더 없음 · JSON 아님 · 빈 본문 — 관측 결과로 읽지 않는다")
        void envelopeViolations(CapturedOutput output) {
            stub(200, failure("ORDER_071"));
            assertUnavailable();
            stub(200, "{" + SUCCESS_HEADER + ",\"dataBody\":null}");
            assertUnavailable();
            stub(200, "{\"dataBody\":" + validObservation() + "}");
            assertUnavailable();
            stub(200, "<html>" + MARKER + "</html>");
            assertUnavailable();
            ORDER.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(200)));
            assertUnavailable();

            assertThat(output.getAll()).contains("order-service observation violates contract.").doesNotContain(MARKER);
        }

        @Test
        @DisplayName("200 계약 위반은 서킷 실패로 센다 — 읽지 못한 본문과 같다. 4xx 만 세지 않는다")
        void contractViolationCountsAsCircuitFailure() {
            List<String> missingDelivered = completeOrderItems().stream().filter(item -> !item.contains("\"DELIVERED\"")).collect(Collectors.toList());
            stub(200, success(observation(missingDelivered, "[]")));
            assertUnavailable();
            stub(200, failure("ORDER_071"));
            assertUnavailable();

            assertThat(circuitBreaker().getMetrics().getNumberOfFailedCalls()).isEqualTo(2);
            assertThat(circuitBreaker().getMetrics().getNumberOfSuccessfulCalls()).isZero();
        }

        @Test
        @DisplayName("건수 합이 long 을 넘으면 판정 합산이 500 으로 깨지기 전에 계약 위반 · AUTH_065 다")
        void countTotalOverflow(CapturedOutput output) {
            List<String> orders = completeOrderItems();
            orders.set(0, orderItem("\"PENDING_PAYMENT\"", String.valueOf(Long.MAX_VALUE)));
            stub(200, success(observation(orders, "[]")));

            assertUnavailable();
            assertThat(output.getAll()).contains("order-service observation violates contract. reason=count total overflows");
            assertThat(circuitBreaker().getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
            "nullOrderList", "nullClaimList", "nullOrderItem", "nullClaimItem", "blankOrderStatus", "nullOrderStatus", "blankClaimType",
            "blankClaimStatus", "negativeOrderCount", "nullOrderCount", "duplicateOrderStatus", "missingKnownOrderStatus", "zeroClaimCount",
            "negativeClaimCount", "nullClaimCount"
        })
        @DisplayName("본문 칸이 계약과 다르면 추측하지 않고 AUTH_065 다. 로그에 응답 값을 남기지 않는다")
        void bodyViolations(String violation, CapturedOutput output) {
            List<String> orders = completeOrderItems();
            String claims = "[]";
            switch (violation) {
                case "nullOrderList" -> orders = null;
                case "nullClaimList" -> claims = "null";
                case "nullOrderItem" -> orders.add("null");
                case "nullClaimItem" -> claims = "[null]";
                case "blankOrderStatus" -> orders.add(orderItem("\" \"", "0"));
                case "nullOrderStatus" -> orders.add(orderItem("null", "0"));
                case "blankClaimType" -> claims = "[{\"type\":\"\",\"status\":\"REQUESTED\",\"refundFailure\":null,\"count\":1}]";
                case "blankClaimStatus" -> claims = "[{\"type\":\"RETURN\",\"status\":\" \",\"refundFailure\":null,\"count\":1}]";
                case "negativeOrderCount" -> orders.set(0, orderItem("\"PENDING_PAYMENT\"", "-1"));
                case "nullOrderCount" -> orders.set(0, orderItem("\"PENDING_PAYMENT\"", "null"));
                case "duplicateOrderStatus" -> orders.add(orderItem("\"PAID\"", "0"));
                case "missingKnownOrderStatus" -> orders = orders.stream().filter(item -> !item.contains("\"DELIVERED\"")).collect(Collectors.toList());
                case "zeroClaimCount" -> claims = "[{\"type\":\"RETURN\",\"status\":\"REQUESTED\",\"refundFailure\":null,\"count\":0}]";
                case "negativeClaimCount" -> claims = "[{\"type\":\"RETURN\",\"status\":\"REQUESTED\",\"refundFailure\":null,\"count\":-1}]";
                case "nullClaimCount" -> claims = "[{\"type\":\"RETURN\",\"status\":\"REQUESTED\",\"refundFailure\":null,\"count\":null}]";
                default -> throw new IllegalArgumentException(violation);
            }
            String body = orders == null
                ? "{\"observedAt\":\"" + OBSERVED_AT + "\",\"orderStatusCounts\":null,\"claimStatusCounts\":" + claims + ",\"note\":\"" + MARKER + "\"}"
                : observation(orders, claims).replace("\"futureField\":1", "\"note\":\"" + MARKER + "\"");
            stub(200, success(body));

            assertUnavailable();
            assertThat(output.getAll()).contains("order-service observation violates contract. reason=").doesNotContain(MARKER);
        }
    }
}
