package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationDailyMetricsUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiUsagePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Group;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=false", "ai.enabled=false", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationMetricsAdminReadPostgresTest {
    private static final LocalDate FROM = LocalDate.of(2026, 11, 30);
    private static final LocalDate MONTH_START = LocalDate.of(2026, 12, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 3);
    private static final List<String> COUNT_FIELDS = List.of(
        "receivedCount", "handoffRequestedCount", "terminalCount", "resolvedCount", "closedCount", "unconfirmedAiClosureCandidateCount");
    private static final List<String> UNCOMPUTED_FIELDS = List.of("unconfirmedClosureCount", "abandonedCount", "automaticResolutionRate", "recontactRate");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ConversationDailyMetricsUseCase dailyMetrics;
    @MockitoBean private ConversationAiUsagePort ledger;

    @Test
    void seoulMonthBoundaryAndFilteredReadsPreserveStoredZerosAndExplicitUnknowns() throws Exception {
        // 범위 밖 행만 비용 미관측 상태로 두어, 잘못 읽으면 응답 조립 전에 원장 스텁이 호출된다.
        jdbc.update("""
            insert into support.support_cs_daily_metrics
              (metric_date, as_of, received_count, handoff_requested_count, resolved_count, closed_count,
               unconfirmed_ai_closure_candidate_count, ai_usage_captured_at, ai_usage_groups)
            values
              ('2026-12-03', '2026-12-02T16:00:00Z', 8, 4, 0, 0, 0, null, null),
              ('2026-12-01', '2026-11-30T15:00:00.234567Z', 0, 0, 0, 0, 0, '2026-11-30T15:01:00Z', '[]'),
              ('2026-11-30', '2026-11-30T15:00:00Z', 3, 0, 0, 0, 0, '2026-11-30T15:01:00Z', '[]'),
              ('2026-11-29', '2026-11-29T15:00:00Z', 7, 5, 0, 0, 0, null, null)
            """);
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.STAFF).tokenValue();

        JsonNode days = report(FROM, TO, token).path("days");
        assertThat(days.size()).isEqualTo(3);
        var november = days.get(0);
        var december = days.get(1);
        var missing = days.get(2);

        assertThat(november.path("metricDate").asString()).isEqualTo("2026-11-30");
        assertThat(december.path("metricDate").asString()).isEqualTo("2026-12-01");
        assertThat(missing.path("metricDate").asString()).isEqualTo("2026-12-02");
        assertThat(november.path("asOf").asString()).isEqualTo("2026-11-30T15:00:00Z");
        assertThat(december.path("asOf").asString()).isEqualTo("2026-11-30T15:00:00.234567Z");
        assertNullField(missing, "asOf");

        for (String field : COUNT_FIELDS) {
            assertCount(november, field, field.equals("receivedCount") ? 3 : 0);
            assertCount(december, field, 0);
            assertNullField(missing, field);
        }
        assertThat(november.path("handoffRate").isNumber()).isTrue();
        assertThat(november.path("handoffRate").decimalValue()).isZero();
        assertNullField(december, "handoffRate");
        assertNullField(missing, "handoffRate");
        for (String field : UNCOMPUTED_FIELDS) {
            assertNullField(november, field);
            assertNullField(december, field);
            assertNullField(missing, field);
        }

        var beforeMonth = report(FROM, MONTH_START, token).path("days");
        var afterMonth = report(MONTH_START, TO, token).path("days");
        assertThat(beforeMonth.size()).isEqualTo(1);
        assertThat(beforeMonth.get(0)).isEqualTo(november);
        assertThat(afterMonth.size()).isEqualTo(2);
        assertThat(afterMonth.get(0)).isEqualTo(december);
        assertThat(afterMonth.get(1)).isEqualTo(missing);
        verifyNoInteractions(ledger);
    }

    @Test
    void adminReadKeepsItsCohortAndCostCutoffWhenRebuildCommitsDuringLedgerFallback() throws Exception {
        var date = LocalDate.of(2026, 11, 18);
        var earlier = Instant.parse("2026-11-18T02:30:00Z");
        var later = Instant.parse("2026-11-18T03:00:00Z");
        var earlierRequest = Map.of(date, earlier);
        var laterRequest = Map.of(date, later);
        var earlierCost = new Group("support-faq", null, "earlier-model", "USD", null, 7L, 7L, null, null);
        var laterCost = new Group("support-faq", null, "later-model", "USD", null, 13L, 13L, null, null);
        seedReceiptsAndTransitions();

        when(ledger.read(earlierRequest)).thenReturn(Optional.empty());
        assertThat(dailyMetrics.rebuild(date, earlier).aiUsageObservation()).isNull();
        when(ledger.read(laterRequest)).thenReturn(Optional.of(Map.of(date, List.of(laterCost))));
        when(ledger.read(earlierRequest)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            // 관리자가 이전 행을 읽은 뒤, 원장 응답을 받기 전에 별도 재집계가 같은 날짜의 새 행을 커밋한다.
            dailyMetrics.rebuild(date, later);
            return Optional.of(Map.of(date, List.of(earlierCost)));
        });

        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.STAFF).tokenValue();
        var first = report(date, date.plusDays(1), token).path("days").get(0);
        assertThat(first.path("asOf").asString()).isEqualTo(earlier.toString());
        assertCount(first, "receivedCount", 1);
        assertCount(first, "handoffRequestedCount", 0);
        assertThat(first.path("handoffRate").isNumber()).isTrue();
        assertThat(first.path("handoffRate").decimalValue()).isZero();
        assertCost(first, "earlier-model", 7);
        assertNullField(first.path("aiUsage"), "capturedAt");

        var next = report(date, date.plusDays(1), token).path("days").get(0);
        assertThat(next.path("asOf").asString()).isEqualTo(later.toString());
        assertCount(next, "receivedCount", 2);
        assertCount(next, "handoffRequestedCount", 1);
        assertThat(next.path("handoffRate").decimalValue()).isEqualByComparingTo("0.5");
        assertCost(next, "later-model", 13);
        var observation = jdbc.queryForObject(
            "select ai_usage_captured_at from support.support_cs_daily_metrics where metric_date = ?", Timestamp.class, date);
        assertThat(observation).isNotNull();
        assertThat(next.path("aiUsage").path("capturedAt").asString()).isEqualTo(observation.toInstant().toString());

        for (JsonNode day : List.of(first, next)) {
            assertCount(day, "terminalCount", 1);
            assertCount(day, "unconfirmedAiClosureCandidateCount", 1);
            assertNullField(day, "automaticResolutionRate");
        }
        verify(ledger, times(2)).read(earlierRequest);
        verify(ledger).read(laterRequest);
        verifyNoMoreInteractions(ledger);
    }

    private static void assertCost(JsonNode day, String model, long cost) {
        var usage = day.path("aiUsage");
        assertThat(usage.path("status").asString()).isEqualTo("OBSERVED");
        assertThat(usage.path("groups")).hasSize(1);
        var group = usage.path("groups").get(0);
        assertThat(group.path("model").asString()).isEqualTo(model);
        assertCount(group, "settledCostMicros", cost);
    }

    private void seedReceiptsAndTransitions() {
        jdbc.update("""
            insert into support.support_conversation
              (id, member_id, open_member_id, status, channel, locale, last_seq, version, created_at, updated_at)
            values
              (47201, 47201, null, 'RESOLVED', 'WEB', 'KO', 2, 0, '2026-11-18T01:59:00Z', '2026-11-18T02:20:00Z'),
              (47202, 47202, 47202, 'WAITING_AGENT', 'WEB', 'KO', 1, 0, '2026-11-18T02:44:00Z', '2026-11-18T02:50:00Z')
            """);
        jdbc.update("""
            insert into support.support_message
              (id, conversation_id, seq, author_type, author_member_id, client_message_id, source_customer_message_id,
               status, content, created_at, updated_at)
            values
              (472011, 47201, 1, 'CUSTOMER', 47201, '00000000-0000-4000-8000-000000047201', null,
               'COMPLETED', 'First synthetic receipt', '2026-11-18T02:00:00Z', '2026-11-18T02:00:00Z'),
              (472012, 47201, 2, 'AI', null, null, 472011,
               'COMPLETED', 'Synthetic AI reply', '2026-11-18T02:10:00Z', '2026-11-18T02:10:00Z'),
              (472021, 47202, 1, 'CUSTOMER', 47202, '00000000-0000-4000-8000-000000047202', null,
               'COMPLETED', 'Second synthetic receipt', '2026-11-18T02:45:00Z', '2026-11-18T02:45:00Z')
            """);
        jdbc.update("""
            insert into support.support_conversation_event
              (id, conversation_id, kind, from_status, to_status, actor_type, actor_member_id, reason,
               occurred_at, created_at, updated_at)
            values
              (47201, 47201, 'STATUS_CHANGED', 'AI_ACTIVE', 'RESOLVED', 'SYSTEM', null, null,
               '2026-11-18T02:20:00Z', '2026-11-18T02:20:00Z', '2026-11-18T02:20:00Z'),
              (47202, 47202, 'HANDOFF_REQUESTED', 'AI_ACTIVE', 'WAITING_AGENT', 'CUSTOMER', 47202, 'CUSTOMER_REQUEST',
               '2026-11-18T02:50:00Z', '2026-11-18T02:50:00Z', '2026-11-18T02:50:00Z')
            """);
    }

    private JsonNode report(LocalDate from, LocalDate to, String token) throws Exception {
        var response = mvc.perform(get("/api/v1/admin/support/metrics")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .param("from", from.toString()).param("to", to.toString()).param("groupBy", "DAY"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andReturn().getResponse();
        var body = json.readTree(response.getContentAsByteArray()).path("dataBody");
        assertThat(body.path("from").asString()).isEqualTo(from.toString());
        assertThat(body.path("to").asString()).isEqualTo(to.toString());
        assertThat(body.path("zone").asString()).isEqualTo("Asia/Seoul");
        return body;
    }

    private static void assertCount(JsonNode day, String field, long expected) {
        var count = day.path(field);
        assertThat(count.isIntegralNumber()).as(field).isTrue();
        assertThat(count.longValue()).as(field).isEqualTo(expected);
    }

    private static void assertNullField(JsonNode day, String field) {
        assertThat(day.path(field).isNull()).as(field).isTrue();
    }
}
