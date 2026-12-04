package com.commercefoundry.domainlayer.storenavigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.storenavigation.application.exception.StoreNavigationErrorCode;
import com.commercefoundry.domainlayer.storenavigation.application.exception.StoreNavigationException;
import com.commercefoundry.domainlayer.storenavigation.application.port.out.StoreNavigationCategoryQueryPort;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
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

@SpringBootTest
@ActiveProfiles("test")
class StoreNavigationCategoryClientTest {
    private static final String PATH = "/internal/v1/products/categories/existing";
    private static final AtomicInteger STATUS = new AtomicInteger(200);
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicReference<URI> REQUEST_URI = new AtomicReference<>();
    private static final AtomicReference<List<String>> AUTH = new AtomicReference<>();
    private static final HttpServer SERVER = startServer();

    @Autowired StoreNavigationCategoryQueryPort categories;
    @Autowired CircuitBreakerRegistry circuits;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.storeNavigationCategoryClient.url",
            () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
    }

    @BeforeEach
    void reset() {
        CALLS.set(0);
        STATUS.set(200);
        circuits.circuitBreaker("product-service").reset();
    }

    @AfterAll
    static void stopServer() {
        SERVER.stop(0);
    }

    @Test
    void sendsAllIdsAndOneServiceTokenToTheProductEndpoint() {
        long largeId = 4611686018427387910L;
        assertThat(categories.allExist(List.of(42L, largeId))).isTrue();
        assertThat(REQUEST_URI.get().getPath()).isEqualTo(PATH);
        assertThat(REQUEST_URI.get().getQuery()).isEqualTo("ids=42&ids=" + largeId);
        assertThat(AUTH.get()).singleElement().satisfies(header -> {
            assertThat(header).startsWith("Bearer ");
            var token = InternalTokenDecoderFactory.create(TestServiceTokens.properties("product-service"), Clock.systemUTC())
                .decode(header.substring("Bearer ".length()));
            assertThat(token.getAudience()).containsExactly("product-service");
            assertThat(token.getClaimAsString("iss")).isEqualTo("operations-service");
        });
    }

    @Test
    void remoteFailureAndOpenCircuitReportUnavailableWithoutRetry() {
        STATUS.set(503);
        assertUnavailable();
        assertThat(CALLS.get()).isOne();
        circuits.circuitBreaker("product-service").transitionToOpenState();
        assertUnavailable();
        assertThat(CALLS.get()).isOne();
    }

    private void assertUnavailable() {
        assertThatThrownBy(() -> categories.allExist(List.of(42L)))
            .isInstanceOfSatisfying(StoreNavigationException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(StoreNavigationErrorCode.CATEGORY_LOOKUP_UNAVAILABLE));
    }

    private static HttpServer startServer() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(PATH, exchange -> {
                CALLS.incrementAndGet();
                REQUEST_URI.set(exchange.getRequestURI());
                AUTH.set(exchange.getRequestHeaders().getOrDefault("Authorization", List.of()));
                byte[] body = """
                    {"dataHeader":{"success":true},"dataBody":["42","4611686018427387910"]}
                    """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                try {
                    exchange.sendResponseHeaders(STATUS.get(), body.length);
                    exchange.getResponseBody().write(body);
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
}
