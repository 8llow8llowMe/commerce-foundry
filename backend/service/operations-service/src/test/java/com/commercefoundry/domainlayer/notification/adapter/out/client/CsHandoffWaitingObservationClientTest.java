package com.commercefoundry.domainlayer.notification.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffWaitingObservationPort;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffWaitingPage;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 실제 Feign 파이프라인(서비스 토큰 · Jackson 디코딩 · 기본 ErrorDecoder · 서킷)으로 support 장기 미수락 관측 흉내 서버를 부른다(#471 PR-2b).
 * 요청 모양 · 커서 · 토큰 대상 · 필요한 칸만 읽기 · 엄격한 계약 검증 · 실패를 원인 없는 예외로 바꾸기 · 계약 위반이 서킷 실패로 세지지 않음을 본다.
 */
@SpringBootTest(properties = {"operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:cs-handoff-observation-http;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class CsHandoffWaitingObservationClientTest {
    private static final String PATH = "/internal/v1/support/handoff-observations";
    private static final String SENTINEL = "SENTINEL_PRIVATE_CONVERSATION_BODY";
    private static final Instant OBSERVED = Instant.parse("2026-12-16T09:45:00.123456Z");
    private static final AtomicReference<String> BODY = new AtomicReference<>();
    private static final AtomicInteger STATUS = new AtomicInteger(200);
    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();
    private static final List<String> AUTHORIZATIONS = new CopyOnWriteArrayList<>();
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    private static final HttpServer SERVER = start();

    @Autowired CsHandoffWaitingObservationPort source;
    @Autowired CircuitBreakerRegistry circuits;

    private static HttpServer start() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(EXECUTOR);
            server.createContext(PATH, exchange -> {
                REQUESTS.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath() + "?" + exchange.getRequestURI().getRawQuery());
                AUTHORIZATIONS.add(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] bytes = BODY.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                try {
                    exchange.sendResponseHeaders(STATUS.get(), bytes.length == 0 ? -1 : bytes.length);
                    exchange.getResponseBody().write(bytes);
                } catch (IOException ignored) {
                    // 클라이언트가 먼저 끊었다.
                } finally {
                    exchange.close();
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void url(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.csHandoffWaitingObservationClient.url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
    }

    @AfterAll
    static void close() {
        SERVER.stop(0);
        EXECUTOR.shutdownNow();
    }

    @BeforeEach
    void reset() {
        REQUESTS.clear();
        AUTHORIZATIONS.clear();
        STATUS.set(200);
        BODY.set(page("OPEN", "[" + item("\"7340032019324928\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + ","
            + item("\"9007199254740993\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]", "true"));
        circuit().reset();
    }

    private CircuitBreaker circuit() {
        return circuits.circuitBreaker("support-service");
    }

    static String item(String conversationId, String requestedAt, String waitingSince) {
        return "{\"conversationId\":" + conversationId + ",\"handoffRequestedAt\":\"" + requestedAt + "\",\"waitingSince\":\"" + waitingSince
            + "\",\"memberId\":\"" + SENTINEL + "\"}";
    }

    static String page(String businessHours, String items, String hasMore) {
        return "{\"dataHeader\":{\"success\":true,\"resultCode\":null,\"resultMessage\":null,\"fieldErrors\":null},\"dataBody\":{"
            + "\"observedAt\":\"" + OBSERVED + "\",\"businessHours\":{\"code\":\"" + businessHours + "\",\"name\":\"상담 영업시간 안\",\"description\":\"\"},"
            + "\"items\":" + items + ",\"hasMore\":" + hasMore + "}}";
    }

    @Test
    void sendsTheFirstPageWithoutCursorAndAScopedServiceToken() {
        var page = source.observe(30, 2, null);

        assertThat(page.observedAt()).isEqualTo(OBSERVED);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.items()).containsExactly(
            new CsHandoffWaitingPage.Waiting(7_340_032_019_324_928L, Instant.parse("2026-12-16T07:00:00Z"), Instant.parse("2026-12-16T09:00:00Z")),
            new CsHandoffWaitingPage.Waiting(9_007_199_254_740_993L, Instant.parse("2026-12-16T07:00:00Z"), Instant.parse("2026-12-16T09:00:00Z")));
        assertThat(page.nextCursor()).isEqualTo(new CsHandoffWaitingPage.Cursor(Instant.parse("2026-12-16T07:00:00Z"), 9_007_199_254_740_993L));
        assertThat(REQUESTS).containsExactly("GET " + PATH + "?minWaitMinutes=30&size=2");
        var jwt = InternalTokenDecoderFactory.create(TestServiceTokens.properties("support-service"), Clock.systemUTC())
            .decode(AUTHORIZATIONS.getFirst().substring(7));
        assertThat(jwt.getAudience()).containsExactly("support-service");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("operations-service");
        assertThat(circuit().getMetrics().getNumberOfSuccessfulCalls()).isEqualTo(1);
    }

    /** 다음 페이지는 직전 마지막 item 을 그대로 넘긴다 — 시각은 ISO-8601 UTC, 아이디는 양의 long 문자열. */
    @Test
    void sendsTheCursorOfThePreviousPage() {
        BODY.set(page("OPEN", "[" + item("\"42\"", "2026-12-16T07:00:00.123456Z", "2026-12-16T09:00:00Z") + "]", "false"));

        var page = source.observe(1440, 100, new CsHandoffWaitingPage.Cursor(Instant.parse("2026-12-16T07:00:00.123456Z"), 41));

        assertThat(page.items()).extracting(CsHandoffWaitingPage.Waiting::conversationId).containsExactly(42L);
        assertThat(page.nextCursor()).isNull();
        assertThat(REQUESTS).containsExactly("GET " + PATH
            + "?minWaitMinutes=1440&size=100&afterHandoffRequestedAt=2026-12-16T07%3A00%3A00.123456Z&afterConversationId=41");
    }

    @Test
    void closedOrUnconfiguredBusinessHoursWithAnEmptyListIsAnEmptyLastPage() {
        for (var code : List.of("CLOSED", "NOT_CONFIGURED", "OPEN")) {
            BODY.set(page(code, "[]", "false"));
            var page = source.observe(30, 100, null);
            assertThat(page.items()).isEmpty();
            assertThat(page.hasMore()).isFalse();
        }
    }

    static Stream<Arguments> invalidBodies() {
        String one = "[" + item("\"42\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]";
        return Stream.of(
            Arguments.of("success false", page("OPEN", one, "false").replace("\"success\":true", "\"success\":false")),
            Arguments.of("no header", "{\"dataBody\":{}}"),
            Arguments.of("body null", "{\"dataHeader\":{\"success\":true},\"dataBody\":null}"),
            Arguments.of("root array", "[]"),
            Arguments.of("observedAt missing", page("OPEN", one, "false").replace("\"observedAt\":\"" + OBSERVED + "\",", "")),
            Arguments.of("observedAt bad", page("OPEN", one, "false").replace(OBSERVED.toString(), "yesterday")),
            Arguments.of("businessHours missing", page("OPEN", one, "false").replaceFirst("\"businessHours\":\\{[^}]*},", "")),
            Arguments.of("businessHours string", page("OPEN", one, "false").replaceFirst("\"businessHours\":\\{[^}]*}", "\"businessHours\":\"OPEN\"")),
            Arguments.of("closed with items", page("CLOSED", one, "false")),
            Arguments.of("items object", page("OPEN", "{}", "false")),
            Arguments.of("items over size", page("OPEN", "[" + item("\"1\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + ","
                + item("\"2\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "," + item("\"3\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z")
                + "]", "false")),
            Arguments.of("id number", page("OPEN", "[" + item("42", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]", "false")),
            Arguments.of("id zero", page("OPEN", "[" + item("\"0\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]", "false")),
            Arguments.of("id leading zero", page("OPEN", "[" + item("\"042\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]", "false")),
            Arguments.of("id overflow", page("OPEN", "[" + item("\"9223372036854775808\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]", "false")),
            Arguments.of("requestedAt bad", page("OPEN", "[" + item("\"42\"", "today", "2026-12-16T09:00:00Z") + "]", "false")),
            Arguments.of("waitingSince before request", page("OPEN", "[" + item("\"42\"", "2026-12-16T07:00:00Z", "2026-12-16T06:59:59Z") + "]", "false")),
            Arguments.of("waitingSince after observation", page("OPEN", "[" + item("\"42\"", "2026-12-16T07:00:00Z", "2026-12-16T09:45:01Z") + "]", "false")),
            Arguments.of("descending", page("OPEN", "[" + item("\"42\"", "2026-12-16T08:00:00Z", "2026-12-16T09:00:00Z") + ","
                + item("\"43\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]", "false")),
            Arguments.of("duplicate", page("OPEN", "[" + item("\"42\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + ","
                + item("\"42\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]", "false")),
            Arguments.of("hasMore string", page("OPEN", one, "\"false\"")),
            Arguments.of("hasMore empty", page("OPEN", "[]", "true")),
            Arguments.of("sentinel body", "\"" + SENTINEL + "\""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidBodies")
    void contractViolationIsUnavailableOutsideTheCircuit(String description, String body, CapturedOutput output) {
        BODY.set(body);
        unavailable(null);
        assertThat(REQUESTS).hasSize(1);
        // 계약 위반은 우리 쪽 해석 문제다. 서킷 실패로 세지 않는다.
        assertThat(circuit().getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(output.getAll()).doesNotContain(SENTINEL);
    }

    /** 커서를 줬는데 커서보다 앞(같거나 이른) item 이 오면 되감기다. */
    @Test
    void itemsNotAfterTheCursorAreAContractViolation() {
        BODY.set(page("OPEN", "[" + item("\"42\"", "2026-12-16T07:00:00Z", "2026-12-16T09:00:00Z") + "]", "false"));
        unavailable(new CsHandoffWaitingPage.Cursor(Instant.parse("2026-12-16T07:00:00Z"), 42));
        unavailable(new CsHandoffWaitingPage.Cursor(Instant.parse("2026-12-16T07:00:01Z"), 1));
    }

    @Test
    void serverErrorsCountAsCircuitFailuresAndClientErrorsDoNotAndNeitherRetries(CapturedOutput output) {
        BODY.set("{\"dataHeader\":{\"success\":false,\"resultCode\":\"" + SENTINEL + "\"},\"dataBody\":null}");
        for (int status : List.of(500, 503)) {
            STATUS.set(status);
            unavailable(null);
        }
        assertThat(circuit().getMetrics().getNumberOfFailedCalls()).isEqualTo(2);
        for (int status : List.of(400, 401, 403)) {
            STATUS.set(status);
            unavailable(null);
        }
        assertThat(circuit().getMetrics().getNumberOfFailedCalls()).isEqualTo(2);
        assertThat(REQUESTS).hasSize(5);
        assertThat(output.getAll()).doesNotContain(SENTINEL);
    }

    @Test
    void openCircuitDoesNotCallSupport() {
        circuit().transitionToOpenState();
        unavailable(null);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void invalidRequestFailsBeforeRemoteCall() {
        for (var request : List.of(new int[] {0, 100}, new int[] {1441, 100}, new int[] {30, 0}, new int[] {30, 101})) {
            assertThatThrownBy(() -> source.observe(request[0], request[1], null)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(REQUESTS).isEmpty();
    }

    private void unavailable(CsHandoffWaitingPage.Cursor after) {
        assertThatThrownBy(() -> source.observe(30, 2, after)).isInstanceOfSatisfying(IllegalStateException.class, exception -> {
            assertThat(exception.getMessage()).isEqualTo("CS handoff observation unavailable");
            assertThat(exception.getCause()).isNull();
        });
    }
}
