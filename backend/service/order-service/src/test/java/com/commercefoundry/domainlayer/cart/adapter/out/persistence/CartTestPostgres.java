package com.commercefoundry.domainlayer.cart.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 장바구니 영속성 시험이 같은 JVM에서 공유하는 전용 DB.
 * 커밋 픽스처는 장바구니 이탈 시험이 정리하고, Testcontainers는 JVM 종료 시 컨테이너를 정리한다.
 */
final class CartTestPostgres {

    static final String RESOURCE_LOCK = "order-cart-postgres";

    private static final List<String> FIXTURE_TABLES = List.of(
        "orders.cart_item_custom_option",
        "orders.cart_item",
        "orders.cart_abandonment_state",
        "orders.outbox",
        "orders.processed_event",
        "orders.order_request"
    );

    private static final PostgreSQLContainer INSTANCE = start();

    private CartTestPostgres() {
    }

    static PostgreSQLContainer instance() {
        return INSTANCE;
    }

    static void assertEmpty(JdbcTemplate jdbc) {
        for (String table : FIXTURE_TABLES) {
            assertThat(jdbc.queryForObject("select exists (select 1 from " + table + ")", Boolean.class))
                .as("Committed fixtures in %s at the class boundary", table)
                .isFalse();
        }
    }

    static void clearCommittedFixtures(JdbcTemplate jdbc) {
        jdbc.execute("truncate table " + String.join(", ", FIXTURE_TABLES));
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/order-schema.sql");
        postgres.start();
        return postgres;
    }
}
