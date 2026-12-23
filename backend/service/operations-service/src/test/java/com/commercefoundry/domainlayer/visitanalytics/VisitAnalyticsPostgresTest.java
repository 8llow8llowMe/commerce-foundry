package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.scheduler.VisitAnalyticsRetentionScheduler;
import com.commercefoundry.domainlayer.visitanalytics.application.command.RecordPageViewCommand;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Countries;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Country;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Day;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.PageSummary;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Product;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Summary;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitCountry;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitCountryVisitsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitDailyViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageDwellQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitReferrerVisitsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitUtmVisitsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.service.processor.VisitAnalyticsProcessor;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.VisitAnalyticsTestPostgres;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "visit-analytics.enabled=true",
    "visit-analytics.country-read.enabled=true", "visit-analytics.country-retention.enabled=true",
    "visit-analytics.country-collection.enabled=true", "visit-analytics.country-collection.gateway-header.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
// 실제 시각으로 실행되는 보존 작업이 테스트의 고정 날짜 영수증을 삭제하지 않게 한다.
@MockitoBean(types = VisitAnalyticsRetentionScheduler.class)
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(VisitAnalyticsTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class VisitAnalyticsPostgresTest {

    private static final LocalDate REPORT_DAY = LocalDate.of(2026, 12, 10);
    private static final String CLIENT_SUBJECT = "Abcdef123456789_-ABCDE";

    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES = VisitAnalyticsTestPostgres.instance();

    @Autowired private VisitAnalyticsStore adapter;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;

    @BeforeAll
    @AfterAll
    static void verifySharedDatabaseIsEmpty(@Autowired JdbcTemplate jdbc) {
        VisitAnalyticsTestPostgres.assertEmpty(jdbc);
    }

    @AfterEach
    void cleanCommittedFixtures() {
        VisitAnalyticsTestPostgres.cleanCommittedFixtures(jdbc);
    }

    @Test
    void visitSchemaKeepsOnlyReceiptsAndAggregateDimensions() {
        var columns = jdbc.queryForList("""
            select table_name, column_name
            from information_schema.columns
            where table_schema = 'operations' and left(table_name, 6) = 'visit_'
            """).stream().collect(Collectors.groupingBy(row -> (String) row.get("table_name"),
                Collectors.mapping(row -> (String) row.get("column_name"), Collectors.toSet())));

        assertThat(columns).isEqualTo(Map.of(
            "visit_event_receipt", Set.of("event_id", "visit_day"),
            "visit_product_daily", Set.of("product_id", "visit_day", "view_count"),
            "visit_page_daily", Set.of("page", "visit_day", "landing_count", "view_count"),
            "visit_country_daily", Set.of("country_code", "visit_day", "landing_count"),
            "visit_dwell_daily", Set.of("page", "visit_day", "dwell_seconds", "sample_count"),
            "visit_referrer_daily", Set.of("referrer_host", "visit_day", "landing_count"),
            "visit_utm_daily", Set.of("utm_source", "utm_medium", "utm_campaign", "visit_day", "landing_count")));
    }

    @Test
    void concurrentDuplicatesAndDistinctEventsUpdateTheSameCounter() throws Exception {
        var day = LocalDate.of(2026, 11, 27);
        UUID duplicate = UUID.randomUUID();
        var start = new CountDownLatch(1);

        try (var pool = Executors.newFixedThreadPool(4)) {
            var tasks = List.of(duplicate, duplicate, UUID.randomUUID(), UUID.randomUUID()).stream()
                .map(id -> pool.submit(() -> {
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("동시 조회 시작 신호를 받지 못했습니다.");
                    }
                    adapter.recordProductView(id, 42L, day);
                    return null;
                })).toList();
            start.countDown();
            for (var task : tasks) {
                task.get(15, TimeUnit.SECONDS);
            }
        }

        assertThat(adapter.dailyProduct(42L, day, day)).containsExactly(new VisitDailyViewsQueryResult(day, 3L));
        assertThat(jdbc.queryForObject("select count(*) from operations.visit_event_receipt where visit_day = ?", Long.class, day)).isEqualTo(3L);
    }

    @Test
    void productViewReplayAcrossSeoulMonthBoundaryCountsOnlyOnOriginalDay() {
        long productId = 226L;
        UUID originalEventId = UUID.randomUUID();
        UUID newEventId = UUID.randomUUID();
        var monthBoundary = Instant.parse("2026-12-31T15:00:00Z");
        var previousMonthEnd = LocalDate.of(2026, 12, 31);
        var newMonthStart = LocalDate.of(2027, 1, 1);
        var newMonthEnd = LocalDate.of(2027, 1, 31);
        var beforeBoundary = new VisitAnalyticsProcessor(adapter, Clock.fixed(monthBoundary.minusNanos(1), ZoneOffset.UTC));
        var atBoundary = new VisitAnalyticsProcessor(adapter, Clock.fixed(monthBoundary, ZoneOffset.UTC));
        var reporting = new VisitAnalyticsProcessor(adapter, Clock.fixed(Instant.parse("2027-01-31T14:59:59Z"), ZoneOffset.UTC));

        beforeBoundary.recordProductView(originalEventId, productId);
        atBoundary.recordProductView(originalEventId, productId);
        atBoundary.recordProductView(newEventId, productId);

        assertThat(reporting.dailyProduct(productId, previousMonthEnd, newMonthStart))
            .containsExactly(new Day(previousMonthEnd, 1L), new Day(newMonthStart, 1L));
        assertThat(reporting.topProducts(previousMonthEnd.withDayOfMonth(1), previousMonthEnd))
            .filteredOn(product -> product.productId() == productId)
            .containsExactly(new Product(productId, 1L));
        assertThat(reporting.topProducts(newMonthStart, newMonthEnd))
            .filteredOn(product -> product.productId() == productId)
            .containsExactly(new Product(productId, 1L));
        assertThat(jdbc.query("""
            select event_id, visit_day from operations.visit_event_receipt where event_id in (?, ?)
            """, (rs, rowNum) -> Map.entry(rs.getObject("event_id", UUID.class), rs.getObject("visit_day", LocalDate.class)), originalEventId, newEventId))
            .containsExactlyInAnyOrder(Map.entry(originalEventId, previousMonthEnd), Map.entry(newEventId, newMonthStart));
    }

    @Test
    void pageSummaryCountsEachDailyLandingOnlyInTheRequestedMonth() {
        var decemberEnd = LocalDate.of(2026, 12, 31);
        var januaryStart = LocalDate.of(2027, 1, 1);
        var januaryEnd = LocalDate.of(2027, 1, 31);
        var reporting = new VisitAnalyticsProcessor(adapter, Clock.fixed(Instant.parse("2027-01-31T14:59:59Z"), ZoneOffset.UTC));

        adapter.recordPageView(UUID.randomUUID(), decemberEnd, VisitPage.HOME, true, null, null, null);
        adapter.recordPageView(UUID.randomUUID(), januaryStart, VisitPage.HOME, true, null, null, null);
        adapter.recordPageView(UUID.randomUUID(), januaryStart, VisitPage.HOME, true, null, null, null);

        assertThat(reporting.summary(decemberEnd.withDayOfMonth(1), decemberEnd))
            .isEqualTo(new Summary(1L, 1L, null, List.of(new PageSummary(VisitPage.HOME, 1L, 1L, null))));
        assertThat(reporting.summary(januaryStart, januaryEnd))
            .isEqualTo(new Summary(2L, 2L, null, List.of(new PageSummary(VisitPage.HOME, 2L, 2L, null))));
        assertThat(reporting.summary(decemberEnd, januaryStart))
            .isEqualTo(new Summary(3L, 3L, null, List.of(new PageSummary(VisitPage.HOME, 3L, 3L, null))));
    }

    @Test
    void topReferrersCountLandingsByHostAcrossTheSeoulMonthBoundary() {
        var monthBoundary = Instant.parse("2026-12-31T15:00:00Z");
        var decemberEnd = LocalDate.of(2026, 12, 31);
        var januaryStart = LocalDate.of(2027, 1, 1);
        var januaryEnd = LocalDate.of(2027, 1, 31);
        var beforeBoundary = new VisitAnalyticsProcessor(adapter, Clock.fixed(monthBoundary.minusNanos(1), ZoneOffset.UTC));
        var atBoundary = new VisitAnalyticsProcessor(adapter, Clock.fixed(monthBoundary, ZoneOffset.UTC));
        var reporting = new VisitAnalyticsProcessor(adapter, Clock.fixed(Instant.parse("2027-01-31T14:59:59Z"), ZoneOffset.UTC));

        String sharedHost = "shared.example";
        String decemberHost = "december.example";
        String januaryHost = "january.example";
        for (String host : List.of(sharedHost, sharedHost, decemberHost)) {
            beforeBoundary.recordPageView(new RecordPageViewCommand(UUID.randomUUID(), VisitPage.HOME, true, host, null, null));
        }
        for (String host : List.of(sharedHost, januaryHost, januaryHost)) {
            atBoundary.recordPageView(new RecordPageViewCommand(UUID.randomUUID(), VisitPage.HOME, true, host, null, null));
        }

        assertThat(reporting.topReferrers(decemberEnd.withDayOfMonth(1), decemberEnd))
            .containsExactlyInAnyOrder(new Referrer(sharedHost, 2L), new Referrer(decemberHost, 1L));
        assertThat(reporting.topReferrers(januaryStart, januaryEnd))
            .containsExactlyInAnyOrder(new Referrer(sharedHost, 1L), new Referrer(januaryHost, 2L));
        assertThat(reporting.topReferrers(decemberEnd, januaryStart))
            .containsExactlyInAnyOrder(new Referrer(sharedHost, 3L), new Referrer(decemberHost, 1L), new Referrer(januaryHost, 2L));
    }

    @Test
    void retentionKeepsReceiptsAndAggregatesOnTheirInclusiveSeoulCutoffs() {
        // UTC는 12월 31일이지만 서울은 1월 1일이다.
        var retention = new VisitAnalyticsProcessor(adapter, Clock.fixed(Instant.parse("2026-12-31T15:00:00Z"), ZoneOffset.UTC));
        var today = LocalDate.of(2027, 1, 1);
        var receiptCutoff = today.minusDays(6);
        var aggregateCutoff = today.minusDays(399);
        var expiredReceiptDay = receiptCutoff.minusDays(1);
        var expiredAggregateDay = aggregateCutoff.minusDays(1);
        long productId = 22602L;
        var page = VisitPage.CART;
        String referrer = "retention.example";
        var utm = VisitUtm.ofNullable("newsletter", "email", "retention");
        var retainedAggregateDays = List.of(aggregateCutoff, expiredReceiptDay, receiptCutoff, today);
        var fixtureDays = List.of(expiredAggregateDay, aggregateCutoff, expiredReceiptDay, receiptCutoff, today);

        for (var day : fixtureDays) {
            adapter.recordProductView(UUID.randomUUID(), productId, day);
            adapter.recordPageView(UUID.randomUUID(), day, page, true, referrer, utm, null);
            adapter.recordDwell(UUID.randomUUID(), day, page, 30);
        }

        assertThat(receiptCountsByDay()).containsExactlyElementsOf(fixtureDays.stream().map(day -> Map.entry(day, 3L)).toList());
        assertThat(adapter.dailyProduct(productId, expiredAggregateDay, expiredAggregateDay))
            .containsExactly(new VisitDailyViewsQueryResult(expiredAggregateDay, 1L));
        assertTrafficCounters(expiredAggregateDay, page, referrer, utm);

        retention.purgeExpiredData();

        assertThat(receiptCountsByDay()).containsExactly(Map.entry(receiptCutoff, 3L), Map.entry(today, 3L));
        assertThat(adapter.dailyProduct(productId, expiredAggregateDay, today))
            .containsExactlyElementsOf(retainedAggregateDays.stream().map(day -> new VisitDailyViewsQueryResult(day, 1L)).toList());
        assertThat(adapter.pageViews(expiredAggregateDay, expiredAggregateDay)).isEmpty();
        assertThat(adapter.pageDwell(expiredAggregateDay, expiredAggregateDay)).isEmpty();
        assertThat(adapter.topReferrers(expiredAggregateDay, expiredAggregateDay)).isEmpty();
        assertThat(adapter.topUtm(expiredAggregateDay, expiredAggregateDay)).isEmpty();
        for (var day : retainedAggregateDays) {
            assertTrafficCounters(day, page, referrer, utm);
        }
    }

    @Test
    void countryRetentionKeepsTheInclusiveSeoulCutoffDay() {
        var retention = new VisitAnalyticsProcessor(adapter, Clock.fixed(Instant.parse("2026-12-31T15:00:00Z"), ZoneOffset.UTC));
        var aggregateCutoff = LocalDate.of(2027, 1, 1).minusDays(399);
        var expired = aggregateCutoff.minusDays(1);
        for (var day : List.of(expired, aggregateCutoff)) {
            jdbc.update("insert into operations.visit_country_daily (visit_day, country_code, landing_count) values (?, 'US', 1)", day);
        }

        retention.purgeExpiredData();
        assertThat(jdbc.queryForObject("select count(*) from operations.visit_country_daily", Long.class)).isEqualTo(2L);

        retention.purgeExpiredCountryAggregates();
        assertThat(jdbc.queryForList("select visit_day from operations.visit_country_daily", LocalDate.class)).containsExactly(aggregateCutoff);
    }

    @Test
    void excludedProductViewsDoNotEnterReceiptsOrReportsAfterRetry() throws Exception {
        long productId = 22601L;
        UUID accepted = UUID.randomUUID();
        var firstExclusions = submitExcludedProductViews(productId);
        assertNoReceipts(firstExclusions);
        assertThat(productCounters(productId)).isEmpty();

        mvc.perform(productView(accepted, productId, true, "Mozilla/5.0")).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("select visit_day from operations.visit_event_receipt where event_id = ?", LocalDate.class, accepted))
            .isEqualTo(REPORT_DAY);
        assertProductReports(productId, REPORT_DAY);

        // 새 UUID로 다시 보내도 제외되어야 하므로 영수증 중복 제거에 의존하지 않는다.
        var retryExclusions = submitExcludedProductViews(productId);
        assertProductReports(productId, REPORT_DAY);
        assertNoReceipts(firstExclusions);
        assertNoReceipts(retryExclusions);
        assertThat(productCounters(productId)).containsExactly(new VisitDailyViewsQueryResult(REPORT_DAY, 1L));
    }

    @Test
    void excludedPageViewsAndDwellDoNotEnterReceiptsOrTrafficReportsAfterRetry() throws Exception {
        var page = VisitPage.PRODUCT_LIST;
        String referrer = "exclusion.example";
        var utm = VisitUtm.ofNullable("newsletter", "email", "exclusion");
        var firstExclusions = submitExcludedTraffic(page, referrer, utm);
        assertNoTrafficReceipts(firstExclusions);
        assertNoTrafficCounters();

        UUID acceptedPageView = UUID.randomUUID();
        UUID acceptedDwell = UUID.randomUUID();
        mvc.perform(trafficEvent(pageView(acceptedPageView, page, referrer, utm, true), "Mozilla/5.0")).andExpect(status().isNoContent());
        mvc.perform(trafficEvent(dwell(acceptedDwell, page, true), "Mozilla/5.0")).andExpect(status().isNoContent());
        assertThat(receiptDays(List.of(acceptedPageView, acceptedDwell))).containsOnly(REPORT_DAY).hasSize(2);
        assertTrafficReports(page, referrer, utm);

        // 새 UUID로 다시 보내도 제외되어야 하므로 영수증 중복 제거에 의존하지 않는다.
        var retryExclusions = submitExcludedTraffic(page, referrer, utm);
        assertNoTrafficReceipts(firstExclusions);
        assertNoTrafficReceipts(retryExclusions);
        assertTrafficCounters(REPORT_DAY, page, referrer, utm);
        assertTrafficReports(page, referrer, utm);
        assertThat(jdbc.queryForObject("select count(*) from operations.visit_event_receipt", Long.class)).isEqualTo(2L);
    }

    @Test
    void concurrentDuplicatePageViewsAndDwellCountOnceAndDirectTrafficReadsBackAsNull() throws Exception {
        var day = LocalDate.of(2026, 11, 20);
        UUID duplicate = UUID.randomUUID();
        UUID dwell = UUID.randomUUID();
        var start = new CountDownLatch(1);
        var utm = VisitUtm.ofNullable("newsletter", null, "winter-sale");

        try (var pool = Executors.newFixedThreadPool(4)) {
            var tasks = List.of(
                pool.submit(() -> {
                    await(start);
                    adapter.recordPageView(duplicate, day, VisitPage.PRODUCT_LIST, true, "search.example", utm, null);
                    return null;
                }),
                pool.submit(() -> {
                    await(start);
                    adapter.recordPageView(duplicate, day, VisitPage.PRODUCT_LIST, true, "search.example", utm, null);
                    return null;
                }),
                pool.submit(() -> {
                    await(start);
                    adapter.recordDwell(dwell, day, VisitPage.PRODUCT_LIST, 30);
                    return null;
                }),
                pool.submit(() -> {
                    await(start);
                    adapter.recordDwell(dwell, day, VisitPage.PRODUCT_LIST, 30);
                    return null;
                }));
            start.countDown();
            for (var task : tasks) {
                task.get(15, TimeUnit.SECONDS);
            }
        }
        adapter.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, true, null, null, null);
        adapter.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, false, null, null, null);

        assertThat(adapter.pageViews(day, day)).containsExactlyInAnyOrder(
            new VisitPageViewsQueryResult(VisitPage.PRODUCT_LIST, 1L, 1L), new VisitPageViewsQueryResult(VisitPage.HOME, 2L, 1L));
        assertThat(adapter.pageDwell(day, day)).containsExactly(new VisitPageDwellQueryResult(VisitPage.PRODUCT_LIST, 30L, 1L));
        assertThat(adapter.topReferrers(day, day)).containsExactly(new VisitReferrerVisitsQueryResult(null, 1L), new VisitReferrerVisitsQueryResult("search.example", 1L));
        assertThat(adapter.topUtm(day, day)).containsExactly(new VisitUtmVisitsQueryResult("newsletter", null, "winter-sale", 1L));
    }

    @Test
    void landingPageViewsCountTheirCountryOnceAndReadBackThroughTheCountryReport() {
        var day = LocalDate.of(2026, 11, 15);
        UUID duplicate = UUID.randomUUID();
        // 서울 2026-11-16 정오 — 조회 기간 검증(오늘 이전 · 400일 안)을 통과하는 고정 시각이다.
        var reporting = new VisitAnalyticsProcessor(adapter, Clock.fixed(Instant.parse("2026-11-16T03:00:00Z"), ZoneOffset.UTC));

        adapter.recordPageView(duplicate, day, VisitPage.HOME, true, null, null, VisitCountry.of("KR"));
        adapter.recordPageView(duplicate, day, VisitPage.HOME, true, null, null, VisitCountry.of("KR"));
        adapter.recordPageView(UUID.randomUUID(), day, VisitPage.PRODUCT_LIST, true, "search.example", null, VisitCountry.of("KR"));
        adapter.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, true, null, null, VisitCountry.unknown());
        adapter.recordPageView(UUID.randomUUID(), day, VisitPage.CART, false, null, null, VisitCountry.of("US"));
        adapter.recordPageView(UUID.randomUUID(), day, VisitPage.CART, true, null, null, null);

        assertThat(jdbc.query("select country_code, landing_count from operations.visit_country_daily where visit_day = ? order by country_code",
            (rs, rowNum) -> Map.entry(rs.getString("country_code"), rs.getLong("landing_count")), day))
            .containsExactly(Map.entry("", 1L), Map.entry("KR", 2L));
        assertThat(adapter.countryVisits(day, day))
            .containsExactly(new VisitCountryVisitsQueryResult("KR", 2L), new VisitCountryVisitsQueryResult(null, 1L));
        assertThat(reporting.countries(day, day)).isEqualTo(new Countries(3L, List.of(new Country("KR", 2L), new Country(null, 1L))));
        assertThat(jdbc.queryForObject("select count(*) from operations.visit_event_receipt where visit_day = ?", Long.class, day)).isEqualTo(5L);
    }

    /** 완료 기준 한 흐름 — HTTP 로 받은 상품 조회와 게이트웨이 국가 헤더가 주소 원문 없이 쌓이고 어드민 집계로 읽힌다. */
    @Test
    void httpEventsReachDailyPeriodAndCountryReportsWithoutStoringTheClientAddress() throws Exception {
        long productId = 22681L;
        String forwardedIp = "192.0.2.71";
        String peerIp = "198.51.100.72";
        String browser = "Mozilla/5.0";
        VisitUtm utm = new VisitUtm("newsletter", "email", "country-flow");
        adapter.recordProductView(UUID.randomUUID(), productId, REPORT_DAY.minusDays(1));
        UUID replayedProduct = UUID.randomUUID();
        for (UUID eventId : List.of(replayedProduct, replayedProduct, UUID.randomUUID())) {
            mvc.perform(fromClient(productView(eventId, productId, true, browser), forwardedIp, peerIp)).andExpect(status().isNoContent());
        }
        String korea = pageView(UUID.randomUUID(), VisitPage.PRODUCT_DETAIL, "search.example", utm, true);
        // 같은 UUID 재전송은 국가가 달라도 다시 세지 않는다
        for (String country : List.of("KR", "US")) {
            mvc.perform(fromClient(trafficEvent(korea, browser), forwardedIp, peerIp).header("X-Visit-Country", country)).andExpect(status().isNoContent());
        }
        for (String country : List.of("KR", "US", "kr")) {
            String event = pageView(UUID.randomUUID(), VisitPage.PRODUCT_DETAIL, "search.example", utm, true);
            mvc.perform(fromClient(trafficEvent(event, browser), forwardedIp, peerIp).header("X-Visit-Country", country)).andExpect(status().isNoContent());
        }

        mvc.perform(report("/products/" + productId + "/daily")).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody[*].day").value(contains(REPORT_DAY.minusDays(1).toString(), REPORT_DAY.toString())))
            .andExpect(jsonPath("$.dataBody[*].views").value(contains(1, 2)));
        mvc.perform(report("/products/top")).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody", hasSize(1)))
            .andExpect(jsonPath("$.dataBody[0].productId").value(Long.toString(productId)))
            .andExpect(jsonPath("$.dataBody[0].views").value(3));
        mvc.perform(report("/countries")).andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.totalVisits").value(4))
            .andExpect(jsonPath("$.dataBody.rows[*].countryCode").value(contains("KR", "US", null)))
            .andExpect(jsonPath("$.dataBody.rows[*].visits").value(contains(2, 1, 1)));
        mvc.perform(report("/summary")).andExpect(status().isOk()).andExpect(jsonPath("$.dataBody.visits").value(4));

        List<String> tables = jdbc.queryForList(
            "select table_name from information_schema.tables where table_schema = 'operations' and left(table_name, 6) = 'visit_'", String.class);
        assertThat(tables).contains("visit_event_receipt", "visit_product_daily", "visit_country_daily");
        assertThat(tables.stream().flatMap(table -> jdbc.queryForList("select * from operations." + table).stream()).map(Object::toString))
            .isNotEmpty().allSatisfy(row -> assertThat(row).doesNotContainIgnoringCase(forwardedIp, peerIp, CLIENT_SUBJECT));
    }

    private static MockHttpServletRequestBuilder fromClient(MockHttpServletRequestBuilder request, String forwardedIp, String peerIp) {
        return request.header("X-Forwarded-For", forwardedIp).with(servletRequest -> {
            servletRequest.setRemoteAddr(peerIp);
            return servletRequest;
        });
    }

    private static MockHttpServletRequestBuilder report(String path) {
        return get("/api/v1/admin/analytics" + path).param("from", REPORT_DAY.withDayOfMonth(1).toString()).param("to", REPORT_DAY.toString())
            .header(HttpHeaders.AUTHORIZATION, adminBearer());
    }

    private List<Map.Entry<LocalDate, Long>> receiptCountsByDay() {
        return jdbc.query("""
            select visit_day, count(*) as receipt_count
            from operations.visit_event_receipt
            group by visit_day
            order by visit_day
            """, (rs, rowNum) -> Map.entry(rs.getObject("visit_day", LocalDate.class), rs.getLong("receipt_count")));
    }

    private void assertTrafficCounters(LocalDate day, VisitPage page, String referrer, VisitUtm utm) {
        assertThat(adapter.pageViews(day, day)).as("Page views on %s", day)
            .containsExactly(new VisitPageViewsQueryResult(page, 1L, 1L));
        assertThat(adapter.pageDwell(day, day)).as("Dwell on %s", day)
            .containsExactly(new VisitPageDwellQueryResult(page, 30L, 1L));
        assertThat(adapter.topReferrers(day, day)).as("Referrers on %s", day)
            .containsExactly(new VisitReferrerVisitsQueryResult(referrer, 1L));
        assertThat(adapter.topUtm(day, day)).as("UTM on %s", day)
            .containsExactly(new VisitUtmVisitsQueryResult(utm.source(), utm.medium(), utm.campaign(), 1L));
    }

    private List<UUID> submitExcludedProductViews(long productId) throws Exception {
        UUID bot = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        UUID withoutConsent = UUID.randomUUID();
        mvc.perform(productView(bot, productId, true, "ExampleCrawler/2")).andExpect(status().isNoContent());
        mvc.perform(productView(admin, productId, true, "Mozilla/5.0").header(HttpHeaders.AUTHORIZATION, adminBearer()))
            .andExpect(status().isNoContent());
        mvc.perform(productView(withoutConsent, productId, false, "Mozilla/5.0")).andExpect(status().isNoContent());
        return List.of(bot, admin, withoutConsent);
    }

    /** 봇 · 인증된 운영자 · User-Agent 없음 · 미동의 요청마다 유입 페이지 조회와 체류를 하나씩 보낸다. */
    private List<UUID> submitExcludedTraffic(VisitPage page, String referrer, VisitUtm utm) throws Exception {
        var excluded = new ArrayList<UUID>();
        for (int i = 0; i < 2; i++) {
            boolean pageView = i == 0;
            UUID bot = UUID.randomUUID();
            UUID admin = UUID.randomUUID();
            UUID withoutAgent = UUID.randomUUID();
            UUID withoutConsent = UUID.randomUUID();
            mvc.perform(trafficEvent(trafficBody(pageView, bot, page, referrer, utm, true), "ExampleCrawler/2"))
                .andExpect(status().isNoContent());
            mvc.perform(trafficEvent(trafficBody(pageView, admin, page, referrer, utm, true), "Mozilla/5.0")
                    .header(HttpHeaders.AUTHORIZATION, adminBearer()))
                .andExpect(status().isNoContent());
            mvc.perform(trafficEvent(trafficBody(pageView, withoutAgent, page, referrer, utm, true), null))
                .andExpect(status().isNoContent());
            mvc.perform(trafficEvent(trafficBody(pageView, withoutConsent, page, referrer, utm, false), "Mozilla/5.0"))
                .andExpect(status().isNoContent());
            excluded.addAll(List.of(bot, admin, withoutAgent, withoutConsent));
        }
        return excluded;
    }

    private static String trafficBody(boolean pageView, UUID eventId, VisitPage page, String referrer, VisitUtm utm, boolean consent) {
        return pageView ? pageView(eventId, page, referrer, utm, consent) : dwell(eventId, page, consent);
    }

    private void assertNoTrafficReceipts(List<UUID> excluded) {
        assertThat(receiptDays(excluded)).isEmpty();
    }

    private List<LocalDate> receiptDays(List<UUID> eventIds) {
        String placeholders = String.join(", ", Collections.nCopies(eventIds.size(), "?"));
        return jdbc.queryForList("select visit_day from operations.visit_event_receipt where event_id in (" + placeholders + ")",
            LocalDate.class, eventIds.toArray());
    }

    private void assertNoTrafficCounters() {
        for (String table : List.of("visit_page_daily", "visit_dwell_daily", "visit_referrer_daily", "visit_utm_daily")) {
            assertThat(jdbc.queryForObject("select count(*) from operations." + table, Long.class)).as(table).isZero();
        }
    }

    private void assertTrafficReports(VisitPage page, String referrer, VisitUtm utm) throws Exception {
        String analytics = "/api/v1/admin/analytics";
        String day = REPORT_DAY.toString();
        mvc.perform(get(analytics + "/summary").param("from", day).param("to", day).header(HttpHeaders.AUTHORIZATION, adminBearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody.pageViews").value(1))
            .andExpect(jsonPath("$.dataBody.visits").value(1))
            .andExpect(jsonPath("$.dataBody.averageDwellSeconds").value(30))
            .andExpect(jsonPath("$.dataBody.pages", hasSize(1)))
            .andExpect(jsonPath("$.dataBody.pages[0].page.code").value(page.name()));
        mvc.perform(get(analytics + "/referrers").param("from", day).param("to", day).header(HttpHeaders.AUTHORIZATION, adminBearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody", hasSize(1)))
            .andExpect(jsonPath("$.dataBody[0].host").value(referrer))
            .andExpect(jsonPath("$.dataBody[0].visits").value(1));
        mvc.perform(get(analytics + "/utm").param("from", day).param("to", day).header(HttpHeaders.AUTHORIZATION, adminBearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody", hasSize(1)))
            .andExpect(jsonPath("$.dataBody[0].source").value(utm.source()))
            .andExpect(jsonPath("$.dataBody[0].medium").value(utm.medium()))
            .andExpect(jsonPath("$.dataBody[0].campaign").value(utm.campaign()))
            .andExpect(jsonPath("$.dataBody[0].visits").value(1));
    }

    private static MockHttpServletRequestBuilder trafficEvent(String body, String agent) {
        var request = post("/api/v1/analytics/events").contentType(MediaType.APPLICATION_JSON)
            .header("X-Client-Subject", CLIENT_SUBJECT).content(body);
        return agent == null ? request : request.header(HttpHeaders.USER_AGENT, agent);
    }

    private static String pageView(UUID eventId, VisitPage page, String referrer, VisitUtm utm, boolean consent) {
        return """
            {"type":"PAGE_VIEW","eventId":"%s","page":"%s","landing":true,"referrerHost":"%s",
             "utmSource":"%s","utmMedium":"%s","utmCampaign":"%s","consent":%s}
            """.formatted(eventId, page.name(), referrer, utm.source(), utm.medium(), utm.campaign(), consent);
    }

    private static String dwell(UUID eventId, VisitPage page, boolean consent) {
        return """
            {"type":"DWELL","eventId":"%s","page":"%s","seconds":30,"consent":%s}
            """.formatted(eventId, page.name(), consent);
    }

    private void assertNoReceipts(List<UUID> excluded) {
        assertThat(jdbc.queryForList("select event_id from operations.visit_event_receipt where event_id in (?, ?, ?)",
            UUID.class, excluded.toArray())).isEmpty();
    }

    private List<VisitDailyViewsQueryResult> productCounters(long productId) {
        return jdbc.query("""
            select visit_day, view_count from operations.visit_product_daily where product_id = ?
            """, (rs, rowNum) -> new VisitDailyViewsQueryResult(rs.getObject("visit_day", LocalDate.class), rs.getLong("view_count")), productId);
    }

    private void assertProductReports(long productId, LocalDate day) throws Exception {
        String products = "/api/v1/admin/analytics/products";
        mvc.perform(get(products + "/{productId}/daily", productId).param("from", day.toString()).param("to", day.toString())
                .header(HttpHeaders.AUTHORIZATION, adminBearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody", hasSize(1)))
            .andExpect(jsonPath("$.dataBody[0].day").value(day.toString()))
            .andExpect(jsonPath("$.dataBody[0].views").value(1));
        mvc.perform(get(products + "/top").param("from", day.minusDays(6).toString()).param("to", day.toString())
                .header(HttpHeaders.AUTHORIZATION, adminBearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataBody[?(@.productId == '%s')].views", productId).value(contains(1)));
    }

    private static MockHttpServletRequestBuilder productView(UUID eventId, long productId, boolean consent, String agent) {
        return post("/api/v1/analytics/events").contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", CLIENT_SUBJECT)
            .header(HttpHeaders.USER_AGENT, agent).content("""
                {"type":"PRODUCT_VIEW","eventId":"%s","productId":"%s","consent":%s}
                """.formatted(eventId, productId, consent));
    }

    private static String adminBearer() {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
    }

    private static void await(CountDownLatch start) throws InterruptedException {
        if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("동시 수집 시작 신호를 받지 못했습니다.");
        }
    }

    @TestConfiguration
    static class ProductReportClock {
        @Bean
        @Primary
        Clock productReportClock() {
            return Clock.fixed(REPORT_DAY.atTime(3, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        }
    }
}
