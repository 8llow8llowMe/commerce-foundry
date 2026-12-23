package com.commercefoundry.domainlayer.campaign;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.StreamSupport;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 캠페인별 발송 이력 API 를 HTTP 부터 PostgreSQL 까지 통과시켜 캠페인 간 격리 · 커서 결합 · 기간 경계 · 조회 계획을 본다 (#230). */
@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.domainlayer.campaign.MarketingCampaignDeliveryHistoryPostgresTest$DeliverySql"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class MarketingCampaignDeliveryHistoryPostgresTest {

    private static final long CAMPAIGN = 230;
    private static final long OTHER_CAMPAIGN = 2301;
    private static final long MEMBER_ID = 7_700_230L;
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    /** 허용하는 가장 긴 기간(31일)의 끝. */
    private static final Instant TO = FROM.plus(31, ChronoUnit.DAYS);
    private static final Instant TIE = FROM.plus(3, ChronoUnit.DAYS);
    private static final String CAMPAIGN_INDEX = "idx_marketing_delivery_campaign_id_created_at_id";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MockMvcTester mvc;
    @Autowired private JdbcTemplate jdbc;

    /** 저장소가 실제로 보낸 이력 SQL. MockMvc 는 시험 스레드에서 돈다. */
    public static class DeliverySql implements StatementInspector {
        private static final ThreadLocal<String> LAST = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            if (sql.contains("marketing_delivery")) {
                LAST.set(sql);
            }
            return sql;
        }
    }

    @BeforeEach
    void campaigns() {
        for (long id : List.of(CAMPAIGN, OTHER_CAMPAIGN)) {
            jdbc.update("""
                insert into operations.marketing_campaign
                    (id, name, scenario, status, active_scenario, message_subject, message_body, version, created_at, updated_at)
                values (?, 'NAME_SENTINEL', 'RESTOCK', 'ENDED', null, 'SUBJECT_SENTINEL', 'BODY_SENTINEL', 0, now(), now())
                """, id);
        }
    }

    @AfterEach
    void removeFixtures() {
        DeliverySql.LAST.remove();
        jdbc.execute("truncate operations.marketing_delivery, operations.marketing_campaign");
    }

    @Test
    @DisplayName("다음 커서로 끝까지 읽어도 그 캠페인의 예약만 생성 시각 · 아이디 내림차순으로 한 번씩 나온다")
    void pagesStayInsideTheCampaign() {
        // 같은 생성 시각에 두 캠페인과 미귀속 예약을 섞는다
        insert(1, CAMPAIGN, TIE.minusSeconds(1));
        for (long id = 2; id <= 10; id++) {
            insert(id, id % 3 == 0 ? null : id % 3 == 1 ? OTHER_CAMPAIGN : CAMPAIGN, TIE);
        }
        insert(11, CAMPAIGN, TIE.plus(1, ChronoUnit.MICROS));
        insert(12, OTHER_CAMPAIGN, TIE.plusSeconds(1));
        insert(13, null, TIE.plusSeconds(1));

        assertThat(readAll(CAMPAIGN, "", 2)).containsExactly(List.of(11L, 8L), List.of(5L, 2L), List.of(1L));
        assertThat(readAll(OTHER_CAMPAIGN, "", 2)).containsExactly(List.of(12L, 10L), List.of(7L, 4L));
        assertThat(readAll(CAMPAIGN, "", 100)).containsExactly(List.of(11L, 8L, 5L, 2L, 1L));
    }

    @Test
    @DisplayName("응답에는 허용한 칸만 있고 회원 · 대상 키 · 메시지 · 캠페인 이름이 없다")
    void responseCarriesOnlyAllowedFields() {
        insert(9_007_199_254_740_993L, CAMPAIGN, TIE, MarketingDeliveryStatus.STUB_ACCEPTED);

        MvcTestResult result = get(CAMPAIGN, period(FROM, TO));
        JsonNode page = body(result).get("dataBody");

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(page.propertyNames()).containsExactlyInAnyOrder("deliveries", "hasNext", "nextCursor");
        JsonNode delivery = page.at("/deliveries/0");
        assertThat(delivery.propertyNames()).containsExactlyInAnyOrder("deliveryId", "scenario", "status", "createdAt", "scheduledAt", "finishedAt");
        assertThat(delivery.get("deliveryId").stringValue()).isEqualTo("9007199254740993");
        assertThat(delivery.at("/status/code").stringValue()).isEqualTo("STUB_ACCEPTED");
        assertThat(delivery.get("createdAt").stringValue()).isEqualTo(TIE.toString());
        assertThat(delivery.get("scheduledAt").stringValue()).isEqualTo(TIE.plusSeconds(30).toString());
        assertThat(delivery.get("finishedAt").stringValue()).isEqualTo(TIE.plusSeconds(31).toString());
        assertThat(text(result)).doesNotContain(String.valueOf(MEMBER_ID), "subject:", "SENTINEL");
    }

    @Test
    @DisplayName("다른 캠페인 · 기간 · 상태의 커서는 112 이고, 페이지 크기는 바꿔 이어 읽을 수 있다")
    void cursorIsBoundToTheConditions() {
        for (long id = 1; id <= 4; id++) {
            insert(id, CAMPAIGN, TIE);
            insert(id + 10, OTHER_CAMPAIGN, TIE);
        }
        String cursor = "&cursor=" + body(get(CAMPAIGN, period(FROM, TO) + "&size=1")).at("/dataBody/nextCursor").stringValue();

        assertThat(ids(get(CAMPAIGN, period(FROM, TO) + "&size=100" + cursor))).containsExactly(3L, 2L, 1L);
        assertCode(get(OTHER_CAMPAIGN, period(FROM, TO) + "&size=1" + cursor), HttpStatus.BAD_REQUEST, "CAMPAIGN_112");
        assertCode(get(CAMPAIGN, period(FROM.minusSeconds(1), TO.minusSeconds(1)) + cursor), HttpStatus.BAD_REQUEST, "CAMPAIGN_112");
        assertCode(get(CAMPAIGN, period(FROM, TO.minusSeconds(1)) + cursor), HttpStatus.BAD_REQUEST, "CAMPAIGN_112");
        assertCode(get(CAMPAIGN, period(FROM, TO) + "&status=SCHEDULED" + cursor), HttpStatus.BAD_REQUEST, "CAMPAIGN_112");
    }

    @Test
    @DisplayName("깨진 커서는 오류 응답에도 로그에도 원문을 남기지 않는다")
    void brokenCursorIsNotEchoed(CapturedOutput output) {
        String digits = "9876543210987654321";
        String decodable = Base64.getUrlEncoder().withoutPadding()
            .encodeToString((CAMPAIGN + "." + micros(FROM) + "." + micros(TO) + ".-." + digits + ".1").getBytes(StandardCharsets.US_ASCII));

        for (String cursor : List.of("CURSOR_SENTINEL", decodable, "A".repeat(300))) {
            MvcTestResult result = get(CAMPAIGN, period(FROM, TO) + "&cursor=" + cursor);

            assertCode(result, HttpStatus.BAD_REQUEST, "CAMPAIGN_112");
            assertThat(text(result)).doesNotContain(cursor, digits);
            assertThat(output.getAll()).doesNotContain(cursor, digits);
        }
        assertCode(get(CAMPAIGN, period(FROM, TO) + "&cursor="), HttpStatus.BAD_REQUEST, "CAMPAIGN_112");
    }

    @Test
    @DisplayName("없는 캠페인은 404 다. 앞 페이지를 읽은 뒤 없어져도 다음 페이지에서 다시 확인한다")
    void unknownCampaignIsNotFound() {
        insert(1, CAMPAIGN, TIE);
        insert(2, CAMPAIGN, TIE);
        insert(3, 999L, TIE);
        String cursor = "&cursor=" + body(get(CAMPAIGN, period(FROM, TO) + "&size=1")).at("/dataBody/nextCursor").stringValue();

        for (long unknown : List.of(999L, 0L, -230L)) {
            assertCode(get(unknown, period(FROM, TO)), HttpStatus.NOT_FOUND, "CAMPAIGN_003");
        }
        jdbc.update("delete from operations.marketing_campaign where id = ?", CAMPAIGN);
        assertCode(get(CAMPAIGN, period(FROM, TO) + "&size=1" + cursor), HttpStatus.NOT_FOUND, "CAMPAIGN_003");
    }

    @Test
    @DisplayName("기간은 시작을 포함하고 끝을 제외하며 마이크로초 단위로 가른다. 예약이 없는 캠페인은 빈 페이지다")
    void periodIncludesStartAndExcludesEnd() {
        insert(1, CAMPAIGN, FROM.minus(1, ChronoUnit.MICROS));
        insert(2, CAMPAIGN, FROM);
        insert(3, CAMPAIGN, TO.minus(1, ChronoUnit.MICROS));
        insert(4, CAMPAIGN, TO);

        assertThat(ids(get(CAMPAIGN, period(FROM, TO)))).containsExactly(3L, 2L);
        assertThat(ids(get(CAMPAIGN, period(FROM, FROM.plus(1, ChronoUnit.MICROS))))).containsExactly(2L);

        JsonNode empty = body(get(OTHER_CAMPAIGN, period(FROM, TO))).get("dataBody");
        assertThat(empty.get("deliveries")).isEmpty();
        assertThat(empty.get("hasNext").booleanValue()).isFalse();
        assertThat(empty.get("nextCursor").isNull()).isTrue();
    }

    @ParameterizedTest(name = "{0} ~ {1}")
    @CsvSource({
        "2026-11-01T00:00:00Z, 2026-12-02T00:00:00.000001Z", "2026-11-02T00:00:00Z, 2026-11-01T00:00:00Z", "2026-11-01T00:00:00Z, 2026-11-01T00:00:00Z",
        "2026-11-01T00:00:00.000000001Z, 2026-11-02T00:00:00Z", "2026-11-01T00:00:00Z, 2026-11-02T00:00:00.0000005Z",
        "-1000000000-01-01T00:00:00Z, -1000000000-01-02T00:00:00Z"
    })
    void invalidPeriodIsBadRequest(String from, String to) {
        assertCode(get(CAMPAIGN, "?createdFrom=" + from + "&createdTo=" + to), HttpStatus.BAD_REQUEST, "CAMPAIGN_111");
    }

    @Test
    @DisplayName("상태로 거르면 다음 페이지에도 같은 상태만 나온다")
    void statusFilterHoldsAcrossPages() {
        long id = 0;
        for (int round = 0; round < 3; round++) {
            for (MarketingDeliveryStatus status : MarketingDeliveryStatus.values()) {
                insert(++id, CAMPAIGN, TIE, status);
            }
        }
        int statuses = MarketingDeliveryStatus.values().length;

        for (MarketingDeliveryStatus status : MarketingDeliveryStatus.values()) {
            long first = status.ordinal() + 1L;
            assertThat(readAll(CAMPAIGN, "&status=" + status, 2)).containsExactly(List.of(first + 2L * statuses, first + statuses), List.of(first));
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(MemberRole.class)
    @DisplayName("운영자 역할은 모두 읽고, 고객은 403 이다")
    void rolesAreChecked(MemberRole role) {
        insert(1, CAMPAIGN, TIE);

        MvcTestResult result = get(CAMPAIGN, period(FROM, TO), role);

        if (role == MemberRole.CUSTOMER) {
            SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), SecurityErrorCode.FORBIDDEN);
        } else {
            assertThat(ids(result)).containsExactly(1L);
        }
    }

    @Test
    @DisplayName("저장소가 보낸 SQL 은 캠페인 인덱스를 거꾸로 읽어 정렬하지 않고, 뒤 페이지에서도 지난 항목을 다시 훑지 않는다")
    void campaignIndexServesFirstAndDeepPages() {
        // 전체 2만 행이면 analyze 가 표본이 아니라 모든 행을 읽어 통계가 매번 같다
        jdbc.update("""
            insert into operations.marketing_delivery
                (id, created_at, updated_at, member_id, scenario, subject_key, campaign_id, scheduled_at, status, finished_at, version)
            select g, at, at, ?, 'RESTOCK', 'subject:' || g, case g % 10 when 0 then ? when 1 then null else ? end, at, 'SCHEDULED', null, 0
              from (select g, ?::timestamptz + g * interval '1 minute' as at from generate_series(1, 20000) g) rows
            """, MEMBER_ID, CAMPAIGN, OTHER_CAMPAIGN, Timestamp.from(FROM));
        jdbc.execute("analyze operations.marketing_delivery");
        int size = 100;

        JsonNode page = body(get(CAMPAIGN, period(FROM, TO) + "&size=" + size)).get("dataBody");
        assertIndexScan(size, Timestamp.from(FROM), Timestamp.from(TO), CAMPAIGN, size + 1);
        for (int skipped = 0; skipped < 9; skipped++) {
            page = body(get(CAMPAIGN, period(FROM, TO) + "&size=" + size + "&cursor=" + page.get("nextCursor").stringValue())).get("dataBody");
        }
        JsonNode last = page.at("/deliveries/" + (size - 1));
        long afterId = Long.parseLong(last.get("deliveryId").stringValue());
        Timestamp after = Timestamp.from(Instant.parse(last.get("createdAt").stringValue()));
        assertThat(afterId).isEqualTo(20_000 - 10L * (10 * size - 1));

        List<Long> next = ids(get(CAMPAIGN, period(FROM, TO) + "&size=" + size + "&cursor=" + page.get("nextCursor").stringValue()));

        assertThat(next).containsExactlyElementsOf(LongStream.rangeClosed(1, size).mapToObj(step -> afterId - 10 * step).toList());
        assertIndexScan(size, Timestamp.from(FROM), Timestamp.from(TO), after, after, afterId, CAMPAIGN, after, size + 1);
    }

    /** 실행된 SQL 을 같은 인자로 EXPLAIN 한다. 인자 순서가 어긋나면 행 수가 맞지 않는다. */
    private void assertIndexScan(int size, Object... arguments) {
        String plan = jdbc.queryForObject("explain (analyze, format json) " + DeliverySql.LAST.get(), String.class, arguments);
        JsonNode root = JSON.readTree(plan).at("/0/Plan");
        JsonNode scan = root.at("/Plans/0");

        assertThat(root.get("Node Type").stringValue()).as(plan).isEqualTo("Limit");
        assertThat(root.get("Actual Rows").asLong()).as(plan).isEqualTo(size + 1L);
        assertThat(scan.get("Node Type").stringValue()).as(plan).isEqualTo("Index Scan");
        assertThat(scan.get("Index Name").stringValue()).as(plan).isEqualTo(CAMPAIGN_INDEX);
        assertThat(scan.get("Scan Direction").stringValue()).as(plan).isEqualTo("Backward");
        assertThat(scan.get("Index Cond").stringValue()).as(plan).contains("campaign_id", "created_at");
        // 커서와 같은 생성 시각의 행만 걸러 낸다
        assertThat(scan.path("Rows Removed by Filter").asLong(0)).as(plan).isLessThanOrEqualTo(1);
    }

    /** 첫 페이지부터 {@code nextCursor} 가 없을 때까지 읽는다. */
    private List<List<Long>> readAll(long campaignId, String condition, int size) {
        List<List<Long>> pages = new ArrayList<>();
        String cursor = "";
        while (cursor != null) {
            MvcTestResult result = get(campaignId, period(FROM, TO) + condition + "&size=" + size + cursor);
            pages.add(ids(result));
            JsonNode page = body(result).get("dataBody");
            JsonNode next = page.get("nextCursor");
            assertThat(page.get("hasNext").booleanValue()).isEqualTo(!next.isNull());
            cursor = next.isNull() ? null : "&cursor=" + next.stringValue();
        }
        return pages;
    }

    private void insert(long id, Long campaignId, Instant createdAt) {
        insert(id, campaignId, createdAt, MarketingDeliveryStatus.SCHEDULED);
    }

    private void insert(long id, Long campaignId, Instant createdAt, MarketingDeliveryStatus status) {
        Instant scheduledAt = createdAt.plusSeconds(30);
        jdbc.update("""
            insert into operations.marketing_delivery
                (id, created_at, updated_at, member_id, scenario, subject_key, campaign_id, scheduled_at, status, finished_at, version)
            values (?, ?, ?, ?, 'RESTOCK', ?, ?, ?, ?, ?, 0)
            """, id, Timestamp.from(createdAt), Timestamp.from(createdAt), MEMBER_ID, "subject:" + id, campaignId, Timestamp.from(scheduledAt),
            status.name(), status.finished() ? Timestamp.from(scheduledAt.plusSeconds(1)) : null);
    }

    private MvcTestResult get(long campaignId, String query) {
        return get(campaignId, query, MemberRole.STAFF);
    }

    private MvcTestResult get(long campaignId, String query, MemberRole role) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        return mvc.get().uri("/api/v1/admin/campaigns/" + campaignId + "/deliveries" + query).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private static String period(Instant from, Instant to) {
        return "?createdFrom=" + from + "&createdTo=" + to;
    }

    private static long micros(Instant instant) {
        return ChronoUnit.MICROS.between(Instant.EPOCH, instant);
    }

    private static List<Long> ids(MvcTestResult result) {
        assertThat(result).hasStatusOk();
        return StreamSupport.stream(body(result).at("/dataBody/deliveries").spliterator(), false)
            .map(delivery -> Long.valueOf(delivery.get("deliveryId").stringValue())).toList();
    }

    private static void assertCode(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(body(result).at("/dataHeader/resultCode").stringValue()).isEqualTo(code);
    }

    private static JsonNode body(MvcTestResult result) {
        return JSON.readTree(result.getResponse().getContentAsByteArray());
    }

    private static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }
}
