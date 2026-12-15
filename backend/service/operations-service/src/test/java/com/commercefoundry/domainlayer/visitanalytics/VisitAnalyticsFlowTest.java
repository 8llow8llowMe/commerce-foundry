package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "visit-analytics.enabled=true")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class VisitAnalyticsFlowTest {

    private static final String EVENTS = "/api/v1/analytics/events";
    private static final String ANALYTICS = "/api/v1/admin/analytics";
    private static final String PRODUCTS = ANALYTICS + "/products";
    private static final String SUBJECT = "Abcdef123456789_-ABCDE";

    @Autowired private MockMvc mvc;
    @Autowired private VisitAnalyticsStore store;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void countsAnonymousAndMemberViewsOnceAndOffersDailyAndPeriodReports() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        LocalDate yesterday = today.minusDays(1);
        long product = 912345678901234567L;
        UUID anonymous = UUID.randomUUID();
        String first = event(anonymous, product, true);
        mvc.perform(eventRequest(first).contentType(MediaType.TEXT_PLAIN)).andExpect(status().isNoContent());
        mvc.perform(eventRequest(first)).andExpect(status().isNoContent());
        mvc.perform(eventRequest(event(UUID.randomUUID(), product, true)).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.CUSTOMER)))
            .andExpect(status().isNoContent());
        mvc.perform(eventRequest(event(UUID.randomUUID(), product, false))).andExpect(status().isNoContent());
        mvc.perform(eventRequest(event(UUID.randomUUID(), product, true)).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER)))
            .andExpect(status().isNoContent());
        mvc.perform(post(EVENTS).contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", SUBJECT)
            .header(HttpHeaders.USER_AGENT, "ExampleCrawler/2").content(event(UUID.randomUUID(), product, true)))
            .andExpect(status().isNoContent());
        store.recordProductView(UUID.randomUUID(), product, yesterday);
        store.recordProductView(UUID.randomUUID(), 47L, yesterday);

        mvc.perform(report("/top", yesterday, today, MemberRole.ADMIN))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody[0].productId").value(Long.toString(product)))
            .andExpect(jsonPath("$.dataBody[0].views").value(3))
            .andExpect(jsonPath("$.dataBody[1].views").value(1));
        mvc.perform(report("/" + product + "/daily", yesterday, today, MemberRole.OWNER))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody[0].day").value(yesterday.toString()))
            .andExpect(jsonPath("$.dataBody[0].views").value(1))
            .andExpect(jsonPath("$.dataBody[1].views").value(2));
        assertThat(jdbc.queryForObject("select count(*) from operations.visit_event_receipt where event_id = ?", Long.class, anonymous))
            .isEqualTo(1L);
    }

    @Test
    void rejectsUntrustedOversizedAndInvalidInputsAndRestrictsReports() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        mvc.perform(post(EVENTS).content("{}")).andExpect(status().isServiceUnavailable());
        mvc.perform(eventRequest(" ".repeat(1025))).andExpect(status().is(413));
        mvc.perform(eventRequest("{}").contentType(MediaType.APPLICATION_XML)).andExpect(status().isUnsupportedMediaType());
        mvc.perform(eventRequest("{}")).andExpect(status().isBadRequest());
        mvc.perform(eventRequest(event(UUID.randomUUID(), 54L, true) + " {}")).andExpect(status().isBadRequest());
        mvc.perform(get(PRODUCTS + "/top")).andExpect(status().isUnauthorized());
        for (MemberRole role : new MemberRole[]{MemberRole.CUSTOMER, MemberRole.MANAGER, MemberRole.STAFF}) {
            mvc.perform(report("/top", today, today, role)).andExpect(status().isForbidden());
        }
        mvc.perform(report("/top", today.minusDays(31), today, MemberRole.OWNER)).andExpect(status().isBadRequest());
    }

    @Test
    @Transactional
    @ExtendWith(OutputCaptureExtension.class)
    void transportAddressesAndCountryHintsDoNotBecomeVisitData(CapturedOutput output) throws Exception {
        String forwardedIp = "192.0.2.41";
        String peerIp = "198.51.100.42";
        String realIp = "203.0.113.43";
        String referrerHost = "referrer-privacy.example.kr";
        String campaign = "geo-privacy-contract";
        UUID acceptedId = UUID.randomUUID();
        UUID rejectedId = UUID.randomUUID();
        String event = """
            {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","landing":true,"referrerHost":"%s",
             "utmCampaign":"%s","consent":true}
            """;
        String rejectedEvent = event.formatted(rejectedId, referrerHost, campaign);
        long countryRowsBefore = countryRows();

        // 신뢰 헤더가 없으면 전달 주소나 소켓 주소로 헤더 검사를 대체하지 않는다.
        mvc.perform(post(EVENTS).contentType(MediaType.APPLICATION_JSON).header(HttpHeaders.USER_AGENT, "Mozilla/5.0")
            .header("X-Forwarded-For", forwardedIp).header("X-Real-IP", realIp)
            .with(request -> {
                request.setRemoteAddr(peerIp);
                return request;
            }).content(rejectedEvent))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.dataHeader.resultCode").value("VISIT_ANALYTICS_001"));

        // X-Country-Code는 테스트가 보낸 비승인 힌트다. 운영 입력 계약에는 없다.
        mvc.perform(eventRequest(event.formatted(acceptedId, referrerHost, campaign))
            .header("X-Forwarded-For", forwardedIp).header("Forwarded", "for=" + forwardedIp)
            .header("X-Real-IP", realIp).header("X-Country-Code", "KR")
            .with(request -> {
                request.setRemoteAddr(peerIp);
                return request;
            }))
            .andExpect(status().isNoContent());

        for (String extraField : List.of("\"countryCode\":\"KR\"", "\"countryCode\":null", "\"clientIp\":\"" + forwardedIp + "\"")) {
            mvc.perform(eventRequest(rejectedEvent.stripTrailing().replace("}", "," + extraField + "}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.dataHeader.resultCode").value("VISIT_ANALYTICS_100"));
        }
        mvc.perform(eventRequest(event.formatted(rejectedId, realIp, campaign)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.dataHeader.resultCode").value("VISIT_ANALYTICS_100"));

        assertThat(jdbc.queryForList("select event_id from operations.visit_event_receipt where event_id in (?, ?)",
            UUID.class, acceptedId, rejectedId)).containsExactly(acceptedId);
        LocalDate day = jdbc.queryForObject("select visit_day from operations.visit_event_receipt where event_id = ?", LocalDate.class, acceptedId);
        assertThat(jdbc.queryForObject("select landing_count from operations.visit_referrer_daily where visit_day = ? and referrer_host = ?",
            Long.class, day, referrerHost)).isEqualTo(1L);
        assertThat(jdbc.queryForMap("""
            select utm_source, utm_medium, landing_count from operations.visit_utm_daily
            where visit_day = ? and utm_campaign = ?
            """, day, campaign))
            .containsEntry("utm_source", "")
            .containsEntry("utm_medium", "")
            .containsEntry("landing_count", 1L);
        assertThat(jdbc.queryForList("""
            select referrer_host from operations.visit_referrer_daily where visit_day = ?
            union all select utm_source from operations.visit_utm_daily where visit_day = ?
            union all select utm_medium from operations.visit_utm_daily where visit_day = ?
            union all select utm_campaign from operations.visit_utm_daily where visit_day = ?
            """, String.class, day, day, day, day)).allSatisfy(label ->
                assertThat(label).doesNotContainIgnoringCase(forwardedIp, peerIp, realIp, SUBJECT));
        // 국가 수집 플래그 기본값(false)에서는 동의한 유입도 국가 집계를 만들지 않는다
        assertThat(countryRows()).isEqualTo(countryRowsBefore);
        mvc.perform(traffic("/countries", day, day, MemberRole.ADMIN)).andExpect(status().isNotFound())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        assertThat(output.getAll()).doesNotContainIgnoringCase(forwardedIp, peerIp, realIp, SUBJECT);
    }

    @Test
    void countsPageViewsDwellReferrersAndUtmOnceAndReportsThemAsVisitsNotUniqueVisitors() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        UUID campaign = UUID.randomUUID();
        String landingWithCampaign = """
            {"type":"PAGE_VIEW","eventId":"%s","page":"PRODUCT_LIST","landing":true,"referrerHost":"search.example",
             "utmSource":"NewsLetter","utmMedium":"email","utmCampaign":"winter-sale","consent":true}
            """.formatted(campaign);
        mvc.perform(eventRequest(landingWithCampaign).contentType(MediaType.TEXT_PLAIN)).andExpect(status().isNoContent());
        mvc.perform(eventRequest(landingWithCampaign)).andExpect(status().isNoContent());
        mvc.perform(eventRequest(pageView("HOME", true, null, true))).andExpect(status().isNoContent());
        mvc.perform(eventRequest(pageView("PRODUCT_DETAIL", false, "other.example", true))).andExpect(status().isNoContent());
        mvc.perform(eventRequest(pageView("CART", true, "ignored.example", false))).andExpect(status().isNoContent());
        mvc.perform(eventRequest(pageView("CART", true, null, true)).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER)))
            .andExpect(status().isNoContent());
        mvc.perform(eventRequest(dwell("PRODUCT_DETAIL", "40"))).andExpect(status().isNoContent());
        mvc.perform(eventRequest(dwell("PRODUCT_DETAIL", "5000"))).andExpect(status().isNoContent());
        mvc.perform(eventRequest(dwell("HOME", "20"))).andExpect(status().isNoContent());
        // 영수증은 type 을 가리지 않는다 — 페이지 조회와 같은 eventId 의 체류는 재전송으로 보고 버린다(문서: 이벤트마다 새 UUID)
        mvc.perform(eventRequest("""
            {"type":"DWELL","eventId":"%s","page":"PRODUCT_LIST","seconds":300,"consent":true}
            """.formatted(campaign))).andExpect(status().isNoContent());
        // 미동의 체류 · 봇 · 운영자는 세지 않는다
        mvc.perform(eventRequest(dwell("HOME", "20").replace("\"consent\":true", "\"consent\":false"))).andExpect(status().isNoContent());
        mvc.perform(post(EVENTS).contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", SUBJECT)
            .header(HttpHeaders.USER_AGENT, "ExampleBot/1").content(pageView("SEARCH", true, null, true))).andExpect(status().isNoContent());
        mvc.perform(eventRequest(dwell("SEARCH", "20")).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF))).andExpect(status().isNoContent());

        // 체류 (40 + 1800(잘림) + 20) / 3 = 620초, 상품 상세는 (40 + 1800) / 2 = 920초
        mvc.perform(traffic("/summary", today, today, MemberRole.OWNER))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.pageViews").value(3))
            .andExpect(jsonPath("$.dataBody.visits").value(2))
            .andExpect(jsonPath("$.dataBody.averageDwellSeconds").value(620))
            .andExpect(jsonPath("$.dataBody.pages.length()").value(3))
            .andExpect(jsonPath("$.dataBody.pages[0].page.code").value("HOME"))
            .andExpect(jsonPath("$.dataBody.pages[0].page.name").value("메인"))
            .andExpect(jsonPath("$.dataBody.pages[0].averageDwellSeconds").value(20))
            .andExpect(jsonPath("$.dataBody.pages[1].page.code").value("PRODUCT_DETAIL"))
            .andExpect(jsonPath("$.dataBody.pages[1].visits").value(0))
            .andExpect(jsonPath("$.dataBody.pages[1].averageDwellSeconds").value(920))
            .andExpect(jsonPath("$.dataBody.pages[2].page.code").value("PRODUCT_LIST"))
            .andExpect(jsonPath("$.dataBody.pages[2].averageDwellSeconds").value(nullValue()));
        mvc.perform(traffic("/referrers", today, today, MemberRole.ADMIN))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.length()").value(2))
            .andExpect(jsonPath("$.dataBody[0].host").value(nullValue()))
            .andExpect(jsonPath("$.dataBody[0].visits").value(1))
            .andExpect(jsonPath("$.dataBody[1].host").value("search.example"))
            .andExpect(jsonPath("$.dataBody[1].visits").value(1));
        mvc.perform(traffic("/utm", today, today, MemberRole.ADMIN))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.length()").value(1))
            .andExpect(jsonPath("$.dataBody[0].source").value("newsletter"))
            .andExpect(jsonPath("$.dataBody[0].medium").value("email"))
            .andExpect(jsonPath("$.dataBody[0].campaign").value("winter-sale"))
            .andExpect(jsonPath("$.dataBody[0].visits").value(1));
    }

    @Test
    void rejectsPageAndDwellEventsOutsideTheContractIncludingPersonalDataInReferrerOrUtm() throws Exception {
        String id = UUID.randomUUID().toString();
        for (String body : new String[]{
            pageView("UNKNOWN", true, null, true),
            pageView("home", true, null, true),
            pageView("HOME", true, "Search.Example", true),
            pageView("HOME", true, "https://search.example/path", true),
            pageView("HOME", true, "user@mail.example", true),
            pageView("HOME", true, "010-1234-5678.example", true),
            pageView("HOME", false, "user@mail.example", true),
            """
            {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","consent":true}""".formatted(id),
            """
            {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","landing":true,"path":"/orders/1","consent":true}""".formatted(id),
            """
            {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","landing":true,"utmCampaign":"010.1234.5678","consent":true}""".formatted(id),
            """
            {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","landing":true,"utmSource":"a@b","consent":true}""".formatted(id),
            """
            {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","landing":true,"utmMedium":"%s","consent":true}""".formatted(id, "x".repeat(51)),
            dwell("HOME", "0"),
            dwell("HOME", "-1"),
            dwell("HOME", "1.5"),
            dwell("HOME", "\"10\""),
            dwell("UNKNOWN", "10"),
            """
            {"type":"DWELL","eventId":"%s","page":"HOME","consent":true}""".formatted(id),
            """
            {"type":"DWELL","eventId":"%s","page":"HOME","seconds":10,"landing":true,"consent":true}""".formatted(id),
            """
            {"type":"VISIT","eventId":"%s","page":"HOME","consent":true}""".formatted(id)
        }) {
            mvc.perform(eventRequest(body)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.dataHeader.resultCode").value("VISIT_ANALYTICS_100"));
        }
    }

    @Test
    void trafficReportsAreOwnerAndAdminOnlyWithinThirtyOneDays() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        for (String path : new String[]{"/summary", "/referrers", "/utm"}) {
            mvc.perform(get(ANALYTICS + path)).andExpect(status().isUnauthorized());
            for (MemberRole role : new MemberRole[]{MemberRole.CUSTOMER, MemberRole.MANAGER, MemberRole.STAFF}) {
                mvc.perform(traffic(path, today, today, role)).andExpect(status().isForbidden());
            }
            mvc.perform(traffic(path, today.minusDays(31), today, MemberRole.OWNER)).andExpect(status().isBadRequest());
            mvc.perform(get(ANALYTICS + path).param("from", "2026-13-01").param("to", today.toString())
                .header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER))).andExpect(status().isBadRequest());
        }
    }

    @Test
    void referrerHostsBeyondTheDailyCapAreGroupedAsOtherWhileKnownHostsAndDirectTrafficKeepTheirRows() {
        LocalDate day = LocalDate.of(2021, 3, 1);
        jdbc.batchUpdate("insert into operations.visit_referrer_daily (visit_day, referrer_host, landing_count) values (?, ?, 1)",
            java.util.stream.IntStream.range(0, 2000).mapToObj(i -> new Object[]{day, "site" + i + ".example"}).toList());
        store.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, true, "late.example", null, null);
        store.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, true, "late-too.example", null, null);
        store.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, true, "site7.example", null, null);
        store.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, true, null, null, null);

        assertThat(jdbc.queryForObject("select landing_count from operations.visit_referrer_daily where visit_day = ? and referrer_host = '*'",
            Long.class, day)).isEqualTo(2L);
        assertThat(jdbc.queryForObject("select landing_count from operations.visit_referrer_daily where visit_day = ? and referrer_host = ?",
            Long.class, day, "site7.example")).isEqualTo(2L);
        assertThat(jdbc.queryForObject("select landing_count from operations.visit_referrer_daily where visit_day = ? and referrer_host = ''",
            Long.class, day)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from operations.visit_referrer_daily where visit_day = ? and referrer_host like 'late%'",
            Long.class, day)).isZero();
        jdbc.update("delete from operations.visit_referrer_daily where visit_day = ?", day);
        jdbc.update("delete from operations.visit_page_daily where visit_day = ?", day);
    }

    @Test
    void retentionPrunesReceiptsAndCountersAtSeparateCutoffs() {
        LocalDate old = LocalDate.of(2020, 1, 1);
        UUID expired = UUID.randomUUID();
        long product = 99210L;
        store.recordProductView(expired, product, old);
        store.recordProductView(UUID.randomUUID(), product, old.plusDays(1));
        store.recordPageView(UUID.randomUUID(), old, VisitPage.CART, true, "expired.example", VisitUtm.ofNullable("old", null, null), null);
        store.recordDwell(UUID.randomUUID(), old, VisitPage.CART, 10);
        store.purgeBefore(old.plusDays(2), old.plusDays(1));

        assertThat(store.pageViews(old, old)).isEmpty();
        assertThat(store.pageDwell(old, old)).isEmpty();
        assertThat(store.topReferrers(old, old)).isEmpty();
        assertThat(store.topUtm(old, old)).isEmpty();

        assertThat(jdbc.queryForObject("select count(*) from operations.visit_event_receipt where event_id = ?", Long.class, expired))
            .isZero();
        assertThat(store.dailyProduct(product, old, old.plusDays(1))).singleElement()
            .satisfies(row -> assertThat(row.day()).isEqualTo(old.plusDays(1)));
        jdbc.update("delete from operations.visit_product_daily where product_id = ?", product);
    }

    @Test
    void countryRetentionPurgeIsSeparateFromTheOtherAggregates() {
        LocalDate cutoff = LocalDate.of(2020, 6, 1);
        for (var day : List.of(cutoff.minusDays(1), cutoff)) {
            jdbc.update("insert into operations.visit_country_daily (visit_day, country_code, landing_count) values (?, 'KR', 1)", day);
        }
        try {
            store.purgeBefore(cutoff.plusDays(5), cutoff.plusDays(5));
            assertThat(jdbc.queryForObject("select count(*) from operations.visit_country_daily where country_code = 'KR' and visit_day <= ?",
                Long.class, cutoff)).isEqualTo(2L);

            store.purgeCountryBefore(cutoff);
            assertThat(jdbc.queryForList("select visit_day from operations.visit_country_daily where country_code = 'KR' and visit_day <= ?",
                LocalDate.class, cutoff)).containsExactly(cutoff);
        } finally {
            jdbc.update("delete from operations.visit_country_daily where country_code = 'KR' and visit_day <= ?", cutoff);
        }
    }

    private long countryRows() {
        return jdbc.queryForObject("select count(*) from operations.visit_country_daily", Long.class);
    }

    private static MockHttpServletRequestBuilder eventRequest(String body) {
        return post(EVENTS).contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", SUBJECT)
            .header(HttpHeaders.USER_AGENT, "Mozilla/5.0").content(body);
    }

    private static MockHttpServletRequestBuilder traffic(String path, LocalDate from, LocalDate to, MemberRole role) {
        return get(ANALYTICS + path).param("from", from.toString()).param("to", to.toString())
            .header(HttpHeaders.AUTHORIZATION, bearer(role));
    }

    private static String pageView(String page, boolean landing, String referrerHost, boolean consent) {
        String referrer = referrerHost == null ? "" : ",\"referrerHost\":\"" + referrerHost + "\"";
        return """
            {"type":"PAGE_VIEW","eventId":"%s","page":"%s","landing":%s%s,"consent":%s}
            """.formatted(UUID.randomUUID(), page, landing, referrer, consent);
    }

    private static String dwell(String page, String seconds) {
        return """
            {"type":"DWELL","eventId":"%s","page":"%s","seconds":%s,"consent":true}
            """.formatted(UUID.randomUUID(), page, seconds);
    }

    private static MockHttpServletRequestBuilder report(String path, LocalDate from, LocalDate to, MemberRole role) {
        return get(PRODUCTS + path).param("from", from.toString()).param("to", to.toString())
            .header(HttpHeaders.AUTHORIZATION, bearer(role));
    }

    private static String event(UUID eventId, long productId, boolean consent) {
        return """
            {"type":"PRODUCT_VIEW","eventId":"%s","productId":"%s","consent":%s}
            """.formatted(eventId, productId, consent);
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }
}
