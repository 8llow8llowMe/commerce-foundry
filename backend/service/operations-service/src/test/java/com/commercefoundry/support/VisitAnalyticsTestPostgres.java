package com.commercefoundry.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 같은 테스트 JVM에서 방문 분석 수집과 국가별 조회 시험이 공유하는 PostgreSQL.
 * 각 시험은 커밋한 픽스처를 정리하고 Testcontainers는 JVM 종료 시 컨테이너를 정리한다.
 */
public final class VisitAnalyticsTestPostgres {

    public static final String RESOURCE_LOCK = "visit-analytics-postgres";

    private static final List<String> FIXTURE_TABLES = List.of(
        "operations.visit_country_daily",
        "operations.visit_dwell_daily",
        "operations.visit_event_receipt",
        "operations.visit_page_daily",
        "operations.visit_product_daily",
        "operations.visit_referrer_daily",
        "operations.visit_utm_daily"
    );

    private static final PostgreSQLContainer INSTANCE = start();

    private VisitAnalyticsTestPostgres() {
    }

    public static PostgreSQLContainer instance() {
        return INSTANCE;
    }

    public static void assertEmpty(JdbcTemplate jdbc) {
        for (String table : FIXTURE_TABLES) {
            assertThat(jdbc.queryForObject("select exists (select 1 from " + table + ")", Boolean.class))
                .as("Committed fixtures in %s at the class boundary", table)
                .isFalse();
        }
    }

    public static void cleanCommittedFixtures(JdbcTemplate jdbc) {
        // 각 삭제를 별도로 커밋해 국가 조회 컨텍스트의 보존 작업과 여러 테이블의 잠금을 겹쳐 잡지 않는다.
        for (String table : FIXTURE_TABLES) {
            jdbc.update("delete from " + table);
        }
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/operations-schema.sql");
        postgres.start();
        return postgres;
    }
}
