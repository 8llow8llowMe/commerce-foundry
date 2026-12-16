package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "support.ai.enabled=false", "ai.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:support-cost-view;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;INIT=CREATE SCHEMA IF NOT EXISTS support"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ConversationAiUsageMetricsHttpTest {

    private static final String SOURCE = "/internal/v1/ai-usage/support-faq/daily-costs/query";
    private static final LocalDate FIRST = LocalDate.of(2026, 11, 30);
    private static final Instant FIRST_CUTOFF = Instant.parse("2026-11-30T15:00:00.000001Z");
    private static final LocalDate SECOND = FIRST.plusDays(1);
    private static final Instant SECOND_CUTOFF = Instant.parse("2026-12-02T15:00:00Z");
    private static final String FAILURE_SOURCE = "/internal/v1/ai-usage/support-faq/daily-failures";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final List<List<Cutoff>> CALLS = new CopyOnWriteArrayList<>();
    private static final List<String> FAILURE_QUERIES = new CopyOnWriteArrayList<>();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpServer SERVER = startServer();

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void ledgerAddress(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.supportAiUsageMetricsClient.url",
            () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("spring.cloud.openfeign.client.config.supportAiFailureMetricsClient.url",
            () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
    }

    @AfterAll
    static void closeLedger() {
        SERVER.stop(0);
    }

    @Test
    void theAdminViewUsesOneAuthenticatedBatchWithThePersistedCutoffs() throws Exception {
        insertSnapshot(FIRST, FIRST_CUTOFF);
        insertSnapshot(SECOND, SECOND_CUTOFF);
        String staff = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.STAFF).tokenValue();

        var result = mvc.perform(get("/api/v1/admin/support/metrics")
            .param("from", FIRST.toString()).param("to", SECOND.plusDays(2).toString()).param("groupBy", "DAY")
            .header("Authorization", "Bearer " + staff)).andReturn().getResponse();

        assertThat(result.getStatus()).isEqualTo(200);
        assertThat(result.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(CALLS).containsExactly(List.of(new Cutoff(FIRST, FIRST_CUTOFF), new Cutoff(SECOND, SECOND_CUTOFF)));
        var days = JSON.readTree(result.getContentAsByteArray()).path("dataBody").path("days");
        assertThat(days.get(0).path("receivedCount").asLong()).isEqualTo(2);
        assertThat(days.get(0).path("aiUsage").path("status").asString()).isEqualTo("OBSERVED");
        var group = days.get(0).path("aiUsage").path("groups").get(0);
        assertThat(group.path("feature").asString()).isEqualTo("support-faq");
        assertThat(group.path("model").asString()).isEqualTo("fixture-model");
        assertThat(group.path("measuredTokens").path("inputTokens").asLong()).isEqualTo(5);
        assertThat(group.path("measuredCostMicros").asLong()).isZero();
        assertThat(days.get(1).path("aiUsage").path("status").asString()).isEqualTo("UNOBSERVED");
        assertThat(days.get(2).path("aiUsage").path("status").asString()).isEqualTo("NOT_AGGREGATED");
    }

    @Test
    void theAdminViewReadsEndedDaysFailuresWithOneAuthenticatedIsoQuery() throws Exception {
        FAILURE_QUERIES.clear();
        Instant before = Instant.now();
        LocalDate from = LocalDate.ofInstant(before, SEOUL).minusDays(3);
        LocalDate to = LocalDate.ofInstant(before, SEOUL).plusDays(1);
        String staff = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.STAFF).tokenValue();

        var result = mvc.perform(get("/api/v1/admin/support/metrics")
            .param("from", from.toString()).param("to", to.toString()).param("groupBy", "DAY")
            .header("Authorization", "Bearer " + staff)).andReturn().getResponse();
        Instant after = Instant.now();

        assertThat(result.getStatus()).isEqualTo(200);
        assertThat(FAILURE_QUERIES).hasSize(1);
        var query = parameters(FAILURE_QUERIES.getFirst());
        Instant asOf = Instant.parse(query.get("asOf"));
        LocalDate today = LocalDate.ofInstant(asOf, SEOUL);
        assertThat(asOf).isBetween(before.truncatedTo(ChronoUnit.MICROS), after);
        assertThat(query).containsEntry("from", from.toString()).containsEntry("to", today.toString());
        var days = JSON.readTree(result.getContentAsByteArray()).path("dataBody").path("days");
        assertThat(days.size()).isEqualTo(4);
        for (int index = 0; index < days.size(); index++) {
            var aiResponse = days.get(index).path("aiResponse");
            if (!from.plusDays(index).isBefore(today)) {
                assertThat(aiResponse.path("status").asString()).isEqualTo("DAY_OPEN");
                continue;
            }
            assertThat(aiResponse.path("status").asString()).isEqualTo("OBSERVED");
            assertThat(aiResponse.path("failureCount").asLong()).isEqualTo(1);
            assertThat(aiResponse.path("eligibleCallCount").asLong()).isEqualTo(4);
            assertThat(aiResponse.path("failureRate").decimalValue()).isEqualByComparingTo("0.25");
            assertThat(aiResponse.path("provisional").asBoolean()).isTrue();
            assertThat(Instant.parse(aiResponse.path("observedAt").asString())).isEqualTo(asOf);
        }
    }

    private static Map<String, String> parameters(String rawQuery) {
        var parameters = new HashMap<String, String>();
        for (String pair : rawQuery.split("&")) {
            int separator = pair.indexOf('=');
            parameters.put(URLDecoder.decode(pair.substring(0, separator), StandardCharsets.UTF_8),
                URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8));
        }
        return parameters;
    }

    private void insertSnapshot(LocalDate date, Instant cutoff) {
        jdbc.update("""
            insert into support.support_cs_daily_metrics
            (metric_date, as_of, received_count, handoff_requested_count, resolved_count, closed_count, unconfirmed_ai_closure_candidate_count)
            values (?, ?, 2, 0, 0, 0, 0)
            """, date, Timestamp.from(cutoff));
    }

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(SOURCE, ConversationAiUsageMetricsHttpTest::ledger);
            server.createContext(FAILURE_SOURCE, ConversationAiUsageMetricsHttpTest::failures);
            server.start();
            return server;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static void ledger(HttpExchange exchange) throws IOException {
        try (exchange) {
            String token = exchange.getRequestHeaders().getFirst("Authorization");
            if (token == null || !token.startsWith("Bearer ") || !"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            var decoder = InternalTokenDecoderFactory.create(TestServiceTokens.propertiesWithoutPrevious("operations-service"), Clock.systemUTC());
            if (!"support-service".equals(decoder.decode(token.substring(7)).getClaimAsString("iss"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            var days = JSON.readTree(exchange.getRequestBody()).path("days");
            var cutoffs = new ArrayList<Cutoff>();
            for (var day : days) {
                cutoffs.add(new Cutoff(LocalDate.parse(day.path("calledDate").asString()), Instant.parse(day.path("asOf").asString())));
            }
            CALLS.add(cutoffs);
            byte[] response = """
                {"dataHeader":{"success":true},"dataBody":{"zone":"Asia/Seoul","days":%s,"groups":[
                  {"calledDate":"2026-11-30","feature":"support-faq","provider":"openai","model":"fixture-model","costCurrency":"USD",
                   "measuredTokens":{"inputTokens":5,"outputTokens":0,"cacheCreationInputTokens":0,"cacheReadInputTokens":1},
                   "settledCostMicros":0,"measuredCostMicros":0,"estimatedSettledCostMicros":null,"pendingEstimateMicros":null}]}}
                """.formatted(days).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    private static void failures(HttpExchange exchange) throws IOException {
        try (exchange) {
            String token = exchange.getRequestHeaders().getFirst("Authorization");
            if (token == null || !token.startsWith("Bearer ") || !"GET".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            var decoder = InternalTokenDecoderFactory.create(TestServiceTokens.propertiesWithoutPrevious("operations-service"), Clock.systemUTC());
            if (!"support-service".equals(decoder.decode(token.substring(7)).getClaimAsString("iss"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            String rawQuery = exchange.getRequestURI().getRawQuery();
            FAILURE_QUERIES.add(rawQuery);
            var query = parameters(rawQuery);
            LocalDate from = LocalDate.parse(query.get("from"));
            LocalDate to = LocalDate.parse(query.get("to"));
            Instant asOf = Instant.parse(query.get("asOf"));
            var days = from.datesUntil(to).map(date -> ("{\"calledDate\":\"%s\",\"completedCount\":3,\"unusableCount\":0,\"failedCount\":0,"
                + "\"timeoutCount\":1,\"pendingCount\":2,\"notSentCount\":0,\"abandonedCount\":0}").formatted(date)).toList();
            byte[] response = ("{\"dataHeader\":{\"success\":true},\"dataBody\":{\"from\":\"%s\",\"to\":\"%s\",\"zone\":\"Asia/Seoul\","
                + "\"asOf\":\"%s\",\"days\":[%s]}}").formatted(from, to, asOf, String.join(",", days)).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    private record Cutoff(LocalDate date, Instant asOf) {
    }
}
