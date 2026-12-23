package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.visitanalytics.application.command.RecordPageViewCommand;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitCountry;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore;
import com.commercefoundry.domainlayer.visitanalytics.application.service.processor.VisitAnalyticsProcessor;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 게이트웨이 국가 헤더를 믿지 않는(gateway-header 기본 OFF) 국가 수집 경로 (#226) — 모든 유입은 미확인으로 센다. 값은 모두 합성이다. */
@SpringBootTest(properties = {"visit-analytics.enabled=true", "visit-analytics.country-collection.enabled=true",
    "visit-analytics.country-retention.enabled=true"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class VisitCountryCollectionFlowTest {

    private static final String EVENTS = "/api/v1/analytics/events";
    private static final String SUBJECT = "Abcdef123456789_-ABCDE";
    private static final String DOCUMENTATION_IP = "203.0.113.9";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void consentedLandingPageViewsCountAsUnknownCountryOnceAndIgnoreRequestCountryHints() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        long unknownBefore = countryCount(today, "");
        long confirmedBefore = confirmedCountryRows(today);
        UUID landing = UUID.randomUUID();
        String landingEvent = pageView(landing, true, true);

        // X-Country-Code · 전달 IP 헤더는 테스트가 보낸 비승인 힌트다 — 국가 입력으로 읽지 않는다
        mvc.perform(eventRequest(landingEvent).header("X-Country-Code", "KR").header("X-Forwarded-For", DOCUMENTATION_IP)
            .header("Forwarded", "for=" + DOCUMENTATION_IP).header("X-Real-IP", DOCUMENTATION_IP)
            .with(request -> {
                request.setRemoteAddr(DOCUMENTATION_IP);
                return request;
            }))
            .andExpect(status().isNoContent());
        // 같은 UUID 재전송은 영수증이 거른다
        mvc.perform(eventRequest(landingEvent).header("X-Country-Code", "KR")).andExpect(status().isNoContent());
        // 비유입 · 미동의 · 봇 · 운영자는 국가를 세지 않는다
        mvc.perform(eventRequest(pageView(UUID.randomUUID(), false, true)).header("X-Country-Code", "KR")).andExpect(status().isNoContent());
        mvc.perform(eventRequest(pageView(UUID.randomUUID(), true, false)).header("X-Country-Code", "KR")).andExpect(status().isNoContent());
        mvc.perform(post(EVENTS).contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", SUBJECT)
            .header(HttpHeaders.USER_AGENT, "ExampleBot/1").content(pageView(UUID.randomUUID(), true, true))).andExpect(status().isNoContent());
        mvc.perform(eventRequest(pageView(UUID.randomUUID(), true, true)).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER)))
            .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select visit_day from operations.visit_event_receipt where event_id = ?", LocalDate.class, landing))
            .isEqualTo(today);
        assertThat(countryCount(today, "")).isEqualTo(unknownBefore + 1);
        assertThat(confirmedCountryRows(today)).isEqualTo(confirmedBefore);
    }

    @Test
    void gatewayCountryHeaderIsIgnoredWhileItsTrustFlagIsOff() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        long unknownBefore = countryCount(today, "");
        long koreaBefore = countryCount(today, "KR");

        mvc.perform(eventRequest(pageView(UUID.randomUUID(), true, true)).header("X-Visit-Country", "KR")).andExpect(status().isNoContent());

        assertThat(countryCount(today, "")).isEqualTo(unknownBefore + 1);
        assertThat(countryCount(today, "KR")).isEqualTo(koreaBefore);
    }

    @Test
    void visitCountryKeepsOnlyUppercaseIsoCodesAndTreatsEverythingElseAsUnknown() {
        assertThat(VisitCountry.of("KR")).isEqualTo(new VisitCountry("KR"));
        for (String candidate : new String[]{"kr", "ZZ", "KOR", "", null}) {
            assertThat(VisitCountry.of(candidate)).as("candidate %s", candidate).isEqualTo(VisitCountry.unknown());
        }
        assertThat(VisitCountry.unknown().code()).isNull();
        assertThat(VisitCountry.isSupported("US")).isTrue();
        assertThat(VisitCountry.isSupported("us")).isFalse();
        assertThat(VisitCountry.isSupported(null)).isFalse();
    }

    @Test
    void processorPassesTheCountryOnlyForLandingsAndReappliesTheAllowList() {
        VisitAnalyticsStore store = mock(VisitAnalyticsStore.class);
        // 서울 2026-11-16 정오
        var processor = new VisitAnalyticsProcessor(store, Clock.fixed(Instant.parse("2026-11-16T03:00:00Z"), ZoneOffset.UTC));
        LocalDate day = LocalDate.of(2026, 11, 16);
        VisitUtm utm = VisitUtm.ofNullable("newsletter", null, null);
        UUID notLanding = UUID.randomUUID();
        UUID confirmed = UUID.randomUUID();
        UUID forged = UUID.randomUUID();
        UUID off = UUID.randomUUID();

        processor.recordPageView(new RecordPageViewCommand(notLanding, VisitPage.HOME, false, "search.example", utm, VisitCountry.of("KR")));
        processor.recordPageView(new RecordPageViewCommand(confirmed, VisitPage.HOME, true, null, null, VisitCountry.of("KR")));
        processor.recordPageView(new RecordPageViewCommand(forged, VisitPage.HOME, true, null, null, new VisitCountry("kr")));
        processor.recordPageView(new RecordPageViewCommand(off, VisitPage.HOME, true, null, null, null));

        verify(store).recordPageView(eq(notLanding), eq(day), eq(VisitPage.HOME), eq(false), eq(null), eq(null), eq(null));
        verify(store).recordPageView(eq(confirmed), eq(day), eq(VisitPage.HOME), eq(true), eq(null), eq(null), eq(new VisitCountry("KR")));
        verify(store).recordPageView(eq(forged), eq(day), eq(VisitPage.HOME), eq(true), eq(null), eq(null), eq(VisitCountry.unknown()));
        verify(store).recordPageView(eq(off), eq(day), eq(VisitPage.HOME), eq(true), eq(null), eq(null), eq(null));
    }

    private long countryCount(LocalDate day, String code) {
        return jdbc.queryForObject("select coalesce(sum(landing_count), 0) from operations.visit_country_daily where visit_day = ? and country_code = ?",
            Long.class, day, code);
    }

    private long confirmedCountryRows(LocalDate day) {
        return jdbc.queryForObject("select count(*) from operations.visit_country_daily where visit_day = ? and country_code <> ''", Long.class, day);
    }

    private static MockHttpServletRequestBuilder eventRequest(String body) {
        return post(EVENTS).contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", SUBJECT)
            .header(HttpHeaders.USER_AGENT, "Mozilla/5.0").content(body);
    }

    private static String pageView(UUID eventId, boolean landing, boolean consent) {
        return """
            {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","landing":%s,"consent":%s}
            """.formatted(eventId, landing, consent);
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }
}
