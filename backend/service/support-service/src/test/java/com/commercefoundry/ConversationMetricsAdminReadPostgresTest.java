package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiUsagePort;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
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
