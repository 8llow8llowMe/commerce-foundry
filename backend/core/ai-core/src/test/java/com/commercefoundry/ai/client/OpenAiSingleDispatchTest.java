package com.commercefoundry.ai.client;

import static com.commercefoundry.ai.client.OpenAiClientTest.response;
import static com.commercefoundry.ai.client.OpenAiClientTest.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.ai.client.AiClient.SingleDispatchOptions;
import com.commercefoundry.ai.client.AiException.Reason;
import com.commercefoundry.ai.metering.AiCallOutcome.Status;
import com.commercefoundry.ai.properties.AiProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OpenAiSingleDispatchTest {

    private static final String FEATURE = "reorder-explanation";
    private static final AiProperties.Feature OPENAI = new AiProperties.Feature(null, null, null, 1, "openai");
    private static final SingleDispatchOptions LIMITS = new SingleDispatchOptions(Duration.ofSeconds(2), Duration.ofMillis(20), 160);
    private static final AiRequest REQUEST = AiRequest.of(FEATURE, null, "연락처 test@example.com");
    private static final String VALID = response(text("{\"explanation\":\"판매량이 늘었습니다.\"}"), "completed");
    private final List<ObservedRequest> requests = new CopyOnWriteArrayList<>();
    private final List<AutoCloseable> clients = new CopyOnWriteArrayList<>();
    private final RecordingInterceptor meter = new RecordingInterceptor();
    private HttpServer server;
    private ExecutorService executor;
    private volatile Responder responder;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        responder = (exchange, number) -> json(exchange, 200, VALID);
        server.createContext("/", exchange -> {
            try {
                requests.add(new ObservedRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                responder.reply(exchange, requests.size());
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    @AfterEach
    void stop() throws Exception {
        server.stop(0);
        executor.shutdownNow();
        for (AutoCloseable client : clients) {
            client.close();
        }
    }

    @Test
    void sendsOneMaskedStructuredRequestAndMetersTheExactOutputLimit() throws Exception {
        var result = run(client());

        assertThat(result.value().explanation()).isEqualTo("판매량이 늘었습니다.");
        assertThat(requests).hasSize(1);
        ObservedRequest request = requests.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/responses");
        assertThat(request.body()).contains("[EMAIL]").doesNotContain("test@example.com");
        var body = AiJson.MAPPER.readTree(request.body());
        assertThat(body.path("store").asBoolean()).isFalse();
        assertThat(body.path("max_output_tokens").asInt()).isEqualTo(160);
        assertThat(body.at("/text/format/strict").asBoolean()).isTrue();
        assertThat(body.at("/text/format/schema/properties/explanation/type").asText()).isEqualTo("string");
        assertThat(body.at("/text/format/schema/required/0").asText()).isEqualTo("explanation");
        assertThat(meter.contexts.getFirst().maxTokens()).isEqualTo(160);
        assertThat(meter.single().status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void serviceUnavailableWithImmediateRetryHeaderStillMakesOnlyOnePost() {
        responder = (exchange, number) -> {
            exchange.getResponseHeaders().add("Retry-After", "0");
            json(exchange, 503, "{\"error\":{\"message\":\"private vendor diagnostic\",\"type\":\"server_error\"}}");
        };

        assertThatThrownBy(() -> run(client()))
            .isInstanceOfSatisfying(AiException.class, failure -> assertThat(failure.reason()).isEqualTo(Reason.UNAVAILABLE))
            .hasMessageNotContaining("private vendor diagnostic")
            .hasNoCause();
        assertThat(requests).extracting(ObservedRequest::path).containsExactly("/responses");
        assertThat(meter.single().status()).isNotEqualTo(Status.NOT_SENT);
    }

    @ParameterizedTest
    @ValueSource(ints = {307, 308})
    void doesNotFollowRedirectToASecondEndpoint(int code) {
        responder = (exchange, number) -> {
            if (number == 1) {
                exchange.getResponseHeaders().add("Location", baseUrl() + "/alternate");
                json(exchange, code, "{}");
            } else {
                json(exchange, 200, VALID);
            }
        };

        assertThatThrownBy(() -> run(client())).isInstanceOf(AiException.class).hasNoCause();
        assertThat(requests).extracting(ObservedRequest::path).containsExactly("/responses");
        assertThat(meter.single().status()).isNotEqualTo(Status.NOT_SENT);
    }

    @Test
    void responseTimeoutAfterDispatchDoesNotProveNotSent() {
        CountDownLatch release = new CountDownLatch(1);
        responder = (exchange, number) -> await(release);
        var limits = new SingleDispatchOptions(Duration.ofSeconds(1), Duration.ofMillis(20), 160);

        try {
            assertThatThrownBy(() -> client().completeSingleDispatch(REQUEST, Explanation.class, AiOutputValidator.none(), limits))
                .isInstanceOfSatisfying(AiException.class, failure -> assertThat(failure.reason()).isEqualTo(Reason.UNAVAILABLE));
            assertThat(requests).extracting(ObservedRequest::path).containsExactly("/responses");
            assertThat(meter.single().status()).isEqualTo(Status.TIMEOUT);
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"explanation\":42}", "{\"explanation\":1.25}", "{\"explanation\":true}",
        "{\"explanation\":\"a\",\"explanation\":\"b\"}", "{\"explanation\":\"a\",\"extra\":1}",
        "{\"explanation\":\"a\"} true", "{}", "not json"})
    void rejectsMalformedOrCoercedStructuredValuesWithoutAnotherSend(String output) {
        responder = (exchange, number) -> json(exchange, 200, response(text(output), "completed"));

        assertThatThrownBy(() -> run(client()))
            .isInstanceOfSatisfying(AiException.class, failure -> assertThat(failure.reason()).isEqualTo(Reason.INVALID_RESPONSE))
            .hasNoCause();
        assertThat(requests).hasSize(1);
        assertThat(meter.single().status()).isEqualTo(Status.UNUSABLE);
    }

    @Test
    void refusalDoesNotRequestAnotherModel() {
        responder = (exchange, number) -> json(exchange, 200, response("""
            [{"type":"message","id":"msg_1","role":"assistant","status":"completed",
              "content":[{"type":"refusal","refusal":"declined"}]}]
            """, "completed"));

        assertThatThrownBy(() -> run(client()))
            .isInstanceOfSatisfying(AiException.class, failure -> assertThat(failure.reason()).isEqualTo(Reason.REFUSED));
        assertThat(requests).hasSize(1);
        assertThat(meter.single().status()).isNotEqualTo(Status.NOT_SENT);
    }

    @Test
    void explicitOpenAiSelectionIsRequiredBeforeMeteringOrDispatch() {
        AiClient client = client(Map.of(
            "inherited", new AiProperties.Feature(null, null, null, 1),
            "claude", new AiProperties.Feature(null, null, null, 1, "anthropic")), meter);

        for (String feature : List.of("missing", "inherited", "claude")) {
            assertThatThrownBy(() ->
                client.completeSingleDispatch(AiRequest.of(feature, null, "prompt"), Explanation.class, AiOutputValidator.none(), LIMITS))
                .isInstanceOfSatisfying(AiException.class, failure -> assertThat(failure.reason()).isEqualTo(Reason.DISABLED));
        }
        assertThat(requests).isEmpty();
        assertThat(meter.contexts).isEmpty();
    }

    @Test
    void budgetInterceptorRejectsBeforeAnyNetworkRequest() {
        RecordingInterceptor budget = new RecordingInterceptor(context -> {
            throw new AiException(Reason.BUDGET_EXCEEDED, context.feature());
        });

        assertThatThrownBy(() -> run(client(Map.of(FEATURE, OPENAI), budget)))
            .isInstanceOfSatisfying(AiException.class, failure -> assertThat(failure.reason()).isEqualTo(Reason.BUDGET_EXCEEDED));

        assertThat(requests).isEmpty();
        assertThat(budget.contexts.getFirst().maxTokens()).isEqualTo(160);
        assertThat(budget.outcomes).isEmpty();
    }

    @Test
    void singleDispatchSharesPermitWithTheRegularClient() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        responder = (exchange, number) -> {
            entered.countDown();
            await(release);
            json(exchange, 200, response(text("legacy"), "completed"));
        };
        AiClient client = client();
        var ordinary = CompletableFuture.supplyAsync(() -> client.complete(AiRequest.of("legacy", null, "prompt")));

        try {
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> run(client))
                .isInstanceOfSatisfying(AiException.class, failure -> assertThat(failure.reason()).isEqualTo(Reason.BUSY));
            assertThat(requests).hasSize(1);
        } finally {
            release.countDown();
        }
        assertThat(ordinary.get(3, TimeUnit.SECONDS).text()).isEqualTo("legacy");
        assertThat(meter.outcomes).extracting(outcome -> outcome.status()).containsExactly(Status.NOT_SENT, Status.COMPLETED);
    }

    @Test
    void regularCallOnSameClientKeepsItsConfiguredSdkRetries() {
        responder = (exchange, number) -> {
            if (number == 1) {
                exchange.getResponseHeaders().add("Retry-After", "1");
                exchange.getResponseHeaders().add("retry-after-ms", "1");
                json(exchange, 503, "{\"error\":{\"message\":\"unavailable\",\"type\":\"server_error\"}}");
            } else {
                json(exchange, 200, response(text("legacy"), "completed"));
            }
        };

        assertThat(client().complete(AiRequest.of("legacy", null, "prompt")).text()).isEqualTo("legacy");
        assertThat(requests).extracting(ObservedRequest::path).containsExactly("/responses", "/responses");
        assertThat(meter.single().status()).isEqualTo(Status.COMPLETED);
    }

    private AiStructuredResult<Explanation> run(AiClient client) {
        return client.completeSingleDispatch(REQUEST, Explanation.class, AiOutputValidator.none(), LIMITS);
    }

    private AiClient client() {
        return client(Map.of(FEATURE, OPENAI), meter);
    }

    private AiClient client(Map<String, AiProperties.Feature> features, RecordingInterceptor interceptor) {
        AiProperties properties = new AiProperties(
            true, "stub-claude-key", baseUrl(), null, 200,
            Duration.ofSeconds(4), Duration.ofSeconds(4), Duration.ofSeconds(5), 2, 1, Duration.ofSeconds(2),
            true, features, null, 200_000, true, false, "openai",
            new AiProperties.OpenAi("stub-openai-key", baseUrl(), "stub-model"));
        AiClient client = AiClients.create(properties, List.of(interceptor));
        clients.add((AutoCloseable) client);
        return client;
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void json(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    record Explanation(@JsonProperty(required = true) String explanation) {
    }

    private record ObservedRequest(String method, String path, String body) {
    }

    @FunctionalInterface
    private interface Responder {
        void reply(HttpExchange exchange, int number) throws IOException;
    }
}
