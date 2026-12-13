package com.commercefoundry.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 같은 테스트 JVM에서 테마, 내비게이션, 푸터 저장소 시험에 PostgreSQL을 공유한다.
 * 각 시험 클래스는 커밋한 행을 정리하고 Testcontainers는 JVM 종료 시 컨테이너를 정리한다.
 */
public final class StorefrontConfigTestPostgres {

    public static final String RESOURCE_LOCK = "storefront-config-postgres";

    private static final List<String> TABLES = List.of(
        "operations.store_theme",
        "operations.store_theme_publication",
        "operations.store_navigation",
        "operations.store_navigation_revision",
        "operations.store_navigation_item",
        "operations.store_footer",
        "operations.store_footer_revision",
        "operations.store_footer_link"
    );

    private static final PostgreSQLContainer INSTANCE = start();

    private StorefrontConfigTestPostgres() {
    }

    public static PostgreSQLContainer instance() {
        return INSTANCE;
    }

    public static void assertEmpty(JdbcTemplate jdbc) {
        for (String table : TABLES) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Long.class))
                .as("Committed rows in %s at the class boundary", table)
                .isZero();
        }
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/operations-schema.sql");
        postgres.start();
        return postgres;
    }
}
