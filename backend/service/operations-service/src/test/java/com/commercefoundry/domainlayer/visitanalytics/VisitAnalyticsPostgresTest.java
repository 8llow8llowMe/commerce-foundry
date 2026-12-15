package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.scheduler.VisitAnalyticsRetentionScheduler;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Day;
import com.commercefoundry.domainlayer.visitanalytics.application.info.VisitAnalyticsInfos.Product;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore;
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

@SpringBootTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "visit-analytics.enabled=true"})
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
            adapter.recordPageView(UUID.randomUUID(), day, page, true, referrer, utm);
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
                    adapter.recordPageView(duplicate, day, VisitPage.PRODUCT_LIST, true, "search.example", utm);
                    return null;
                }),
                pool.submit(() -> {
                    await(start);
                    adapter.recordPageView(duplicate, day, VisitPage.PRODUCT_LIST, true, "search.example", utm);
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
        adapter.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, true, null, null);
        adapter.recordPageView(UUID.randomUUID(), day, VisitPage.HOME, false, null, null);

        assertThat(adapter.pageViews(day, day)).containsExactlyInAnyOrder(
            new VisitPageViewsQueryResult(VisitPage.PRODUCT_LIST, 1L, 1L), new VisitPageViewsQueryResult(VisitPage.HOME, 2L, 1L));
        assertThat(adapter.pageDwell(day, day)).containsExactly(new VisitPageDwellQueryResult(VisitPage.PRODUCT_LIST, 30L, 1L));
        assertThat(adapter.topReferrers(day, day)).containsExactly(new VisitReferrerVisitsQueryResult(null, 1L), new VisitReferrerVisitsQueryResult("search.example", 1L));
        assertThat(adapter.topUtm(day, day)).containsExactly(new VisitUtmVisitsQueryResult("newsletter", null, "winter-sale", 1L));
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
        return post("/api/v1/analytics/events").contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", "Abcdef123456789_-ABCDE")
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
