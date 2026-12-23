package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Fact;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Task;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Tier;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:operations-assistant-responses;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.jobs.worker.enabled=false", "ai.enabled=true", "ai.provider=anthropic", "ai.api-key=stub-key", "ai.openai.api-key=stub-key",
    "ai.allow-insecure-loopback=true", "ai.connect-timeout=1s", "ai.read-timeout=1s", "ai.request-timeout=2s", "ai.max-retries=0"
})
@ActiveProfiles({"test", "assistant-openai"})
class AssistantResponsesMeteringTest {

    private static final String TERRA = "gpt-6.1-terra";
    private static final String SOL = "gpt-6.2-sol";
    private static final String ASTRA = "gpt-6.3-astra";
    private static final LocalDate SALES_DATE = LocalDate.of(2026, 11, 30);
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final Queue<JsonNode> REQUESTS = new ConcurrentLinkedQueue<>();
    private static final Queue<Reply> REPLIES = new ConcurrentLinkedQueue<>();
    private static final ExecutorService SERVER_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static final HttpServer SERVER = start();

    @Autowired private JdbcTemplate jdbc;
    @Autowired private AssistantModelProcessor processor;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {
        registry.add("ai.openai.base-url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ai.openai.model", () -> TERRA);
    }

    @AfterEach
    void checkStubConsumed() {
        assertThat(REQUESTS).isEmpty();
        assertThat(REPLIES).isEmpty();
    }

    @AfterAll
    static void stop() {
        SERVER.stop(0);
        SERVER_EXECUTOR.shutdownNow();
    }

    @ParameterizedTest
    @CsvSource({
        "SIMPLE_SUMMARY, ROUTINE, gpt-6.1-terra, medium, 301",
        "OPERATIONS_ANALYSIS, IMPORTANT, gpt-6.2-sol, high, 302",
        "SUPPORT_DRAFT, IMPORTANT, gpt-6.2-sol, high, 303"
    })
    void classificationAndSelectionUseServerModels(Task task, Tier tier, String model, String effort, long jobId) {
        REPLIES.add(success(TERRA, "{\"tier\":\"" + tier + "\"}"));
        REPLIES.add(success(model, "{\"factIds\":[\"fact-1\"]}"));

        assertThat(processor.select(task, List.of(new Fact("fact-1", "synthetic")), execution(jobId))).containsExactly("fact-1");

        var classification = request(TERRA, "medium");
        assertThat(classification.at("/input/0/content/0/text").asText()).isEqualTo(task.name());
        var selection = request(model, effort);
        assertThat(JSON.readTree(selection.at("/input/0/content/0/text").asText()).path("task").asText()).isEqualTo(task.name());
        assertCompleted(jobId, "assistant-classification", TERRA);
        assertCompleted(jobId, "assistant-" + tier.name().toLowerCase(Locale.ROOT), model);
    }

    @Test
    void verifiedSalesUsesFinancialModelAndRecordsReasoningInTotalOutputCost() {
        REPLIES.add(success(TERRA, "{\"tier\":\"FINANCIAL\"}"));
        REPLIES.add(success(ASTRA, "{\"factIds\":[\"period-total\",\"day-2026-11-30\"]}"));

        assertThat(processor.selectSalesFacts(salesEvidence(), execution(304))).containsExactly("period-total", "day-2026-11-30");

        request(TERRA, "medium");
        var request = request(ASTRA, "high");
        var input = JSON.readTree(request.at("/input/0/content/0/text").asText());
        assertThat(input.path("task").asText()).isEqualTo("NET_SALES");
        assertThat(input.path("facts").size()).isEqualTo(2);
        assertThat(input.at("/facts/0/value").asText()).isEqualTo("KRW 12000");
        assertThat(request.has("tools")).isFalse();
        assertCompleted(304, "assistant-financial", ASTRA);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "305 | {\"tier\":\"ROUTINE\"}",
        "309 | {\"tier\":\"UNKNOWN\"}",
        "310 | {\"tier\":\"FINANCIAL\",\"model\":\"gpt-6.1-terra\"}"
    })
    void invalidOrUnderclassifiedSalesStopsBeforeSelection(long jobId, String classification) {
        REPLIES.add(success(TERRA, classification));
        assertJobFailure(jobId, "INVALID_CLASSIFICATION", false);
        request(TERRA, "medium");
        assertThat(row(jobId, "assistant-classification")).containsEntry("status", "UNUSABLE");
        assertThat(financialCalls(jobId)).isZero();
    }

    @Test
    void ungroundedSelectionStopsWithoutPublishingFacts() {
        REPLIES.add(success(TERRA, "{\"tier\":\"FINANCIAL\"}"));
        REPLIES.add(success(ASTRA, "{\"factIds\":[\"execute-refund\"]}"));
        assertJobFailure(306, "INVALID_SELECTION", false);
        request(TERRA, "medium");
        request(ASTRA, "high");
        assertThat(row(306, "assistant-financial")).containsEntry("status", "UNUSABLE");
    }

    @Test
    void financialProviderFailureIsRetryableWithoutCheaperModelFallback() {
        REPLIES.add(success(TERRA, "{\"tier\":\"FINANCIAL\"}"));
        REPLIES.add(new Reply(503, "{\"error\":{\"type\":\"server_error\",\"message\":\"synthetic failure\"}}", 0));
        assertJobFailure(307, "UNAVAILABLE", true);
        request(TERRA, "medium");
        request(ASTRA, "high");
        assertThat(row(307, "assistant-financial")).containsEntry("status", "FAILED");
    }

    @Test
    void financialTimeoutIsRetryableWithoutCheaperModelFallback() {
        REPLIES.add(success(TERRA, "{\"tier\":\"FINANCIAL\"}"));
        REPLIES.add(new Reply(200, "{}", 2500));
        assertJobFailure(308, "UNAVAILABLE", true);
        request(TERRA, "medium");
        request(ASTRA, "high");
        assertThat(row(308, "assistant-financial")).containsEntry("status", "TIMEOUT");
    }

    private void assertJobFailure(long jobId, String errorCode, boolean retryable) {
        assertThatThrownBy(() -> processor.selectSalesFacts(salesEvidence(), execution(jobId)))
            .isInstanceOfSatisfying(JobExecutionException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo("ASSISTANT_AI_" + errorCode);
                assertThat(failure.isRetryable()).isEqualTo(retryable);
            });
    }

    private static JobExecution execution(long jobId) {
        var execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(jobId);
        return execution;
    }

    private static AssistantSalesQuestionEvidence salesEvidence() {
        return new AssistantSalesQuestionEvidence(Status.AVAILABLE, CurrencyCode.KRW, Source.job(400),
            List.of(new Day(SALES_DATE, 12000L)), 12000L);
    }

    private static JsonNode request(String model, String effort) {
        var request = REQUESTS.remove();
        assertThat(request.path("model").asText()).isEqualTo(model);
        assertThat(request.at("/reasoning/effort").asText()).isEqualTo(effort);
        assertThat(request.path("store").asBoolean(true)).isFalse();
        assertThat(request.at("/text/format/strict").asBoolean()).isTrue();
        return request;
    }

    private Map<String, Object> row(long jobId, String feature) {
        return jdbc.queryForMap("select * from operations.ai_usage_call where caller_ref = ? and feature = ?", "job:" + jobId, feature);
    }

    private Integer financialCalls(long jobId) {
        return jdbc.queryForObject("select count(*) from operations.ai_usage_call where caller_ref = ? and feature = ?",
            Integer.class, "job:" + jobId, "assistant-financial");
    }

    private void assertCompleted(long jobId, String feature, String model) {
        var row = row(jobId, feature);
        assertThat(row).containsEntry("provider", "openai").containsEntry("requested_model", model)
            .containsEntry("model", model).containsEntry("status", "COMPLETED").containsEntry("structured", true);
        assertThat(((Number) row.get("output_tokens")).longValue()).isEqualTo(5L);
        long expectedCost = switch (model) {
            case TERRA -> 34L;
            case SOL -> 67L;
            case ASTRA -> 266L;
            default -> throw new AssertionError("Unexpected model " + model);
        };
        assertThat(((Number) row.get("cost_micros")).longValue()).isEqualTo(expectedCost);
    }

    private static Reply success(String model, String text) {
        var response = JSON.createObjectNode();
        response.put("id", "resp_synthetic").put("object", "response").put("status", "completed").put("model", model);
        var message = response.putArray("output").addObject().put("type", "message").put("id", "msg_synthetic")
            .put("role", "assistant").put("status", "completed");
        message.putArray("content").addObject().put("type", "output_text").put("text", text).putArray("annotations");
        var usage = response.putObject("usage").put("input_tokens", 12).put("output_tokens", 5);
        usage.putObject("input_tokens_details").put("cached_tokens", 4);
        usage.putObject("output_tokens_details").put("reasoning_tokens", 3);
        return new Reply(200, response.toString(), 0);
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(SERVER_EXECUTOR);
            server.createContext("/responses", exchange -> {
                try (exchange) {
                    REQUESTS.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
                    Reply reply = REPLIES.remove();
                    if (reply.delayMillis() > 0) {
                        Thread.sleep(reply.delayMillis());
                    }
                    byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(reply.status(), bytes.length);
                    exchange.getResponseBody().write(bytes);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new IllegalStateException("Could not start synthetic Responses server", failure);
        }
    }

    private record Reply(int status, String body, long delayMillis) {
    }
}
