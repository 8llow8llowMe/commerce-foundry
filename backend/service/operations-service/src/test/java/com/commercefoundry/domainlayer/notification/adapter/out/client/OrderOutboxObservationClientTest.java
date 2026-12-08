package com.commercefoundry.domainlayer.notification.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentOutboxObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.query.OutboxObservationQueryResult;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {"operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false",
    "operations.notifications.order-outbox-alert.enabled=true",
    "spring.datasource.url=jdbc:h2:mem:order-outbox-contract;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations"})
@ActiveProfiles("test")
class OrderOutboxObservationClientTest {

    private static final String PATH = "/internal/v1/outbox-observations/ready";
    private static final String SENTINEL = "synthetic-order-response-private-sentinel";
    private static final String VALID = """
        {"dataHeader":{"success":true},"dataBody":{"observedAt":"2026-12-08T02:00:00.123456Z",
        "readyUnpublishedCount":0,"oldestReadyAvailableAt":null}}
        """;

    private static final ExecutorService HTTP_WORKERS = Executors.newVirtualThreadPerTaskExecutor();
    private static final AtomicReference<Gate> ORDER_GATE = new AtomicReference<>();
    private static final AtomicReference<String> ORDER_TOKEN = new AtomicReference<>();
    private static final AtomicReference<String> PAYMENT_TOKEN = new AtomicReference<>();
    private static final AtomicReference<String> ORDER_BODY = new AtomicReference<>(VALID);
    private static final AtomicInteger ORDER_STATUS = new AtomicInteger(200);
    private static final AtomicInteger ORDER_CALLS = new AtomicInteger();
    private static final HttpServer SERVER = start();

    @Autowired private OrderOutboxObservationPort order;
    @Autowired private PaymentOutboxObservationPort payment;
    @Autowired private CircuitBreakerRegistry circuits;

    @DynamicPropertySource
    static void urls(DynamicPropertyRegistry registry) {
        var origin = "http://127.0.0.1:" + SERVER.getAddress().getPort();
        registry.add("spring.cloud.openfeign.client.config.orderOutboxObservationClient.url", () -> origin + "/order");
        registry.add("spring.cloud.openfeign.client.config.orderOutboxObservationClient.read-timeout", () -> "10000");
        registry.add("spring.cloud.openfeign.client.config.paymentOutboxObservationClient.url", () -> origin + "/payment");
    }

    @BeforeEach
    void reset() {
        ORDER_GATE.set(null);
        ORDER_TOKEN.set(null);
        PAYMENT_TOKEN.set(null);
        ORDER_BODY.set(VALID);
        ORDER_STATUS.set(200);
        ORDER_CALLS.set(0);
        circuits.circuitBreaker("order-outbox-observation").reset();
        circuits.circuitBreaker("order-service").reset();
        circuits.circuitBreaker("payment-service").reset();
    }

    @AfterAll
    static void closeServer() {
        SERVER.stop(0);
        HTTP_WORKERS.shutdownNow();
    }

    @Test
    void blockedOrderReadDoesNotBlockPaymentAndEachClientSendsItsOwnAudience() throws Exception {
        var gate = new Gate(new CountDownLatch(1), new CountDownLatch(1));
        ORDER_GATE.set(gate);
        var expected = new OutboxObservationQueryResult(Instant.parse("2026-12-08T02:00:00.123456Z"), 0, null);

        try (var calls = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = calls.submit(order::observe);
            try {
                assertThat(gate.entered().await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(calls.submit(payment::observe).get(5, TimeUnit.SECONDS)).isEqualTo(expected);
                assertThat(pending.isDone()).isFalse();
                assertAudience(ORDER_TOKEN.get(), "order-service");
                assertAudience(PAYMENT_TOKEN.get(), "payment-service");
            } finally {
                gate.release().countDown();
            }
            assertThat(pending.get(5, TimeUnit.SECONDS)).isEqualTo(expected);
        }
    }

    @Test
    void failureIsIsolatedWithoutRetryAndCanBeFollowedByAFreshOrderRead() {
        ORDER_BODY.set(SENTINEL);
        ORDER_STATUS.set(503);
        assertUnavailable();
        assertThat(ORDER_CALLS).hasValue(1);

        ORDER_STATUS.set(202);
        ORDER_BODY.set(VALID);
        assertUnavailable();
        assertThat(ORDER_CALLS).hasValue(2);

        ORDER_STATUS.set(200);
        ORDER_BODY.set(VALID.replace("123456Z", "123456789Z"));
        assertUnavailable();
        assertThat(ORDER_CALLS).hasValue(3);

        ORDER_BODY.set(VALID.replace("null", "null,\"unexpected\":true"));
        assertUnavailable();
        assertThat(ORDER_CALLS).hasValue(4);

        var orderCircuit = circuits.circuitBreaker("order-outbox-observation");
        orderCircuit.transitionToOpenState();
        assertUnavailable();
        assertThat(ORDER_CALLS).hasValue(4);
        assertThat(payment.observe().readyUnpublishedCount()).isZero();
        assertThat(circuits.circuitBreaker("order-service").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(circuits.circuitBreaker("payment-service").getState()).isEqualTo(CircuitBreaker.State.CLOSED);

        orderCircuit.reset();
        ORDER_BODY.set(VALID);
        assertThat(order.observe().readyUnpublishedCount()).isZero();
        assertThat(ORDER_CALLS).hasValue(5);
    }

    private void assertUnavailable() {
        assertThatThrownBy(order::observe).isInstanceOfSatisfying(NotificationException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(NotificationErrorCode.ORDER_OUTBOX_OBSERVATION_UNAVAILABLE);
            assertThat(failure.getCause()).isNull();
            assertThat(failure.getMessage()).doesNotContain(SENTINEL);
        });
    }

    private static void assertAudience(String authorization, String audience) {
        assertThat(authorization).startsWith("Bearer ");
        var token = InternalTokenDecoderFactory.create(TestServiceTokens.properties(audience), Clock.systemUTC())
            .decode(authorization.substring("Bearer ".length()));
        assertThat(token.getAudience()).containsExactly(audience);
        assertThat(token.getClaimAsString("iss")).isEqualTo("operations-service");
    }

    private static HttpServer start() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(HTTP_WORKERS);
            server.createContext("/order" + PATH, exchange -> {
                ORDER_CALLS.incrementAndGet();
                ORDER_TOKEN.set(exchange.getRequestHeaders().getFirst("Authorization"));
                var gate = ORDER_GATE.get();
                if (gate != null) {
                    gate.entered().countDown();
                    try {
                        gate.release().await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                respond(exchange, ORDER_STATUS.get(), ORDER_BODY.get());
            });
            server.createContext("/payment" + PATH, exchange -> {
                PAYMENT_TOKEN.set(exchange.getRequestHeaders().getFirst("Authorization"));
                respond(exchange, 200, VALID);
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            int responseStatus = "GET".equals(exchange.getRequestMethod()) ? status : 405;
            exchange.sendResponseHeaders(responseStatus, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private record Gate(CountDownLatch entered, CountDownLatch release) { }
}
