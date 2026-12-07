package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitDailyViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageDwellQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitReferrerVisitsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitUtmVisitsQueryResult;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
class VisitAnalyticsPostgresTest {

    @Container
    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private VisitAnalyticsStore adapter;
    @Autowired private JdbcTemplate jdbc;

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

    private static void await(CountDownLatch start) throws InterruptedException {
        if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("동시 수집 시작 신호를 받지 못했습니다.");
        }
    }
}
