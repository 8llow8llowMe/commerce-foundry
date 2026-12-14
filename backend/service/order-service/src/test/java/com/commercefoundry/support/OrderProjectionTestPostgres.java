package com.commercefoundry.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 주문 관리자 조회와 매출 요약의 PostgreSQL 시험이 같은 JVM에서 공유하는 전용 DB.
 * 클래스별 커밋 픽스처는 JDBC로 정리하며 컨테이너는 Testcontainers가 JVM 종료 시 정리한다.
 */
public final class OrderProjectionTestPostgres {

    public static final String RESOURCE_LOCK = "order-projection-postgres";

    private static final List<String> FIXTURE_TABLES = List.of(
        "orders.claim_item",
        "orders.claim",
        "orders.order_item_custom_option",
        "orders.order_item",
        "orders.order_payment",
        "orders.order_shipping_address",
        "orders.order_status_history",
        "orders.orders"
    );

    private static final PostgreSQLContainer INSTANCE = start();

    private OrderProjectionTestPostgres() {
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
        jdbc.execute("truncate table " + String.join(", ", FIXTURE_TABLES));
        assertEmpty(jdbc);
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/order-schema.sql");
        postgres.start();
        return postgres;
    }
}
