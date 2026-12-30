package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 게이트웨이 국가 헤더를 믿는(gateway-header ON) 국가 수집 경로 (#226). 헤더 · 주소 · HMAC 값은 모두 합성이다. */
@SpringBootTest(properties = {"visit-analytics.enabled=true", "visit-analytics.country-retention.enabled=true",
    "visit-analytics.country-collection.enabled=true", "visit-analytics.country-collection.gateway-header.enabled=true"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class VisitCountryGatewayHeaderFlowTest {

    private static final String VISIT_COUNTRY = "X-Visit-Country";
    private static final String SUBJECT = "Abcdef123456789_-ABCDE";
    private static final String BROWSER = "Mozilla/5.0";
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void singleIsoCodeCountsThatCountryOnceAndLeavesNoAddressOrSubject(CapturedOutput output) throws Exception {
        String forwardedIp = "192.0.2.61";
        String peerIp = "198.51.100.62";
        String unsupported = "synthetic-country-226";
        Map<String, Long> before = countries();
        String event = pageView(UUID.randomUUID(), true, true);

        for (String country : List.of("KR", "KR", "US")) {
            // 같은 UUID 재전송은 국가가 달라도 영수증이 거른다
            mvc.perform(eventRequest(event, BROWSER).header(VISIT_COUNTRY, country).header("X-Forwarded-For", forwardedIp)
                .with(request -> {
                    request.setRemoteAddr(peerIp);
                    return request;
                })).andExpect(status().isNoContent());
        }
        assertThat(countries()).isEqualTo(plusOne(before, "KR"));

        mvc.perform(eventRequest(pageView(UUID.randomUUID(), true, true), BROWSER).header(VISIT_COUNTRY, unsupported)).andExpect(status().isNoContent());
        List<String> tables = jdbc.queryForList(
            "select table_name from information_schema.tables where table_schema = 'operations' and left(table_name, 6) = 'visit_'", String.class);
        assertThat(tables).contains("visit_event_receipt", "visit_country_daily", "visit_page_daily");
        assertThat(tables.stream().flatMap(table -> jdbc.queryForList("select * from operations." + table).stream()).map(Object::toString))
            .isNotEmpty().allSatisfy(row -> assertThat(row).doesNotContainIgnoringCase(forwardedIp, peerIp, SUBJECT, unsupported));
        assertThat(output.getAll()).doesNotContainIgnoringCase(forwardedIp, peerIp, SUBJECT, unsupported);
    }

    /** 누락 · 중복 · 소문자 · 목록 밖 · 세 자리 · 쉼표 결합 · 빈값 · 앞뒤 공백 — 보정도 400 도 하지 않고 미확인으로 센다. */
    @ParameterizedTest
    @MethodSource("unconfirmedHeaders")
    void anythingButOneSupportedCodeIsCountedAsUnknown(List<String> values) throws Exception {
        Map<String, Long> before = countries();
        long landingsBefore = homeLandings();
        // X-Country-Code 는 게이트웨이 계약 밖의 힌트다 — 헤더가 없을 때도 대신 읽지 않는다
        var request = eventRequest(pageView(UUID.randomUUID(), true, true), BROWSER).header("X-Country-Code", "KR");
        if (!values.isEmpty()) {
            request.header(VISIT_COUNTRY, values.toArray());
        }

        mvc.perform(request).andExpect(status().isNoContent());

        assertThat(countries()).isEqualTo(plusOne(before, ""));
        assertThat(homeLandings()).isEqualTo(landingsBefore + 1);
    }

    @Test
    void excludedOrNonLandingPageViewsDoNotCountTheirCountry() throws Exception {
        UUID excludedId = UUID.randomUUID();
        String landing = pageView(excludedId, true, true);
        Map<String, Long> before = countries();
        long landingsBefore = homeLandings();

        mvc.perform(eventRequest(pageView(UUID.randomUUID(), false, true), BROWSER).header(VISIT_COUNTRY, "KR")).andExpect(status().isNoContent());
        mvc.perform(eventRequest(pageView(excludedId, true, false), BROWSER).header(VISIT_COUNTRY, "KR")).andExpect(status().isNoContent());
        mvc.perform(eventRequest(landing, "ExampleBot/1").header(VISIT_COUNTRY, "KR")).andExpect(status().isNoContent());
        for (MemberRole operator : List.of(MemberRole.ADMIN, MemberRole.OWNER, MemberRole.MANAGER, MemberRole.STAFF)) {
            mvc.perform(eventRequest(landing, BROWSER).header(VISIT_COUNTRY, "KR")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, operator).tokenValue()))
                .andExpect(status().isNoContent());
        }

        assertThat(receiptCount(excludedId)).isZero();
        assertThat(homeLandings()).isEqualTo(landingsBefore);
        assertThat(countries()).isEqualTo(before);

        mvc.perform(eventRequest(landing, BROWSER).header(VISIT_COUNTRY, "KR")).andExpect(status().isNoContent());
        assertThat(receiptCount(excludedId)).isEqualTo(1L);
        assertThat(homeLandings()).isEqualTo(landingsBefore + 1);
        assertThat(countries()).isEqualTo(plusOne(before, "KR"));
    }

    @ParameterizedTest
    @MethodSource("repeatedUserAgents")
    void repeatedUserAgentFieldsDoNotConsumeTheEventId(List<String> agents) throws Exception {
        UUID eventId = UUID.randomUUID();
        String event = pageView(eventId, true, true);
        Map<String, Long> countriesBefore = countries();
        long landingsBefore = homeLandings();

        mvc.perform(eventRequest(event, agents.toArray(String[]::new)).header(VISIT_COUNTRY, "US"))
            .andExpect(status().isNoContent());

        assertThat(receiptCount(eventId)).isZero();
        assertThat(homeLandings()).isEqualTo(landingsBefore);
        assertThat(countries()).isEqualTo(countriesBefore);

        mvc.perform(eventRequest(event, BROWSER).header(VISIT_COUNTRY, "KR")).andExpect(status().isNoContent());
        assertThat(receiptCount(eventId)).isEqualTo(1L);
        assertThat(homeLandings()).isEqualTo(landingsBefore + 1);
        assertThat(countries()).isEqualTo(plusOne(countriesBefore, "KR"));

        mvc.perform(eventRequest(event, BROWSER).header(VISIT_COUNTRY, "US")).andExpect(status().isNoContent());
        assertThat(receiptCount(eventId)).isEqualTo(1L);
        assertThat(homeLandings()).isEqualTo(landingsBefore + 1);
        assertThat(countries()).isEqualTo(plusOne(countriesBefore, "KR"));
    }

    private static List<List<String>> repeatedUserAgents() {
        return List.of(List.of(BROWSER, "ExampleBot/1"), List.of("ExampleBot/1", BROWSER), List.of(BROWSER, BROWSER));
    }

    private static List<List<String>> unconfirmedHeaders() {
        return List.of(List.of(), List.of("KR", "US"), List.of("KR", "KR"), List.of("kr"), List.of("ZZ"), List.of("KOR"),
            List.of("KR,US"), List.of(""));
    }

    private Map<String, Long> countries() {
        return jdbc.query("select country_code, landing_count from operations.visit_country_daily where visit_day = ?",
            (rs, rowNum) -> Map.entry(rs.getString("country_code"), rs.getLong("landing_count")), TODAY).stream()
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static Map<String, Long> plusOne(Map<String, Long> counts, String code) {
        var expected = new HashMap<>(counts);
        expected.merge(code, 1L, Long::sum);
        return expected;
    }

    private long homeLandings() {
        return jdbc.queryForObject("select coalesce(sum(landing_count), 0) from operations.visit_page_daily where visit_day = ? and page = 'HOME'",
            Long.class, TODAY);
    }

    private long receiptCount(UUID eventId) {
        return jdbc.queryForObject("select count(*) from operations.visit_event_receipt where event_id = ?", Long.class, eventId);
    }

    private static MockHttpServletRequestBuilder eventRequest(String body, String... agents) {
        return post("/api/v1/analytics/events").contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", SUBJECT)
            .header(HttpHeaders.USER_AGENT, (Object[]) agents).content(body);
    }

    private static String pageView(UUID eventId, boolean landing, boolean consent) {
        return """
            {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","landing":%s,"consent":%s}
            """.formatted(eventId, landing, consent);
    }
}
