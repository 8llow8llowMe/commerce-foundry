package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 주문 요청과 자동 구매 확정 시험이 같은 JVM에서 공유하는 전용 PostgreSQL DB. */
final class OrderRequestConfirmationTestPostgres {

    static final String RESOURCE_LOCK = "order-request-confirmation-postgres";

    private static final List<String> FIXTURE_TABLES = List.of(
        // 주문을 먼저 잠가, 이미 주문을 읽은 자동 확정 워커가 다른 테이블을 쓰고 끝날 때까지 기다린다.
        "orders.orders",
        "orders.order_item",
        "orders.order_item_custom_option",
        "orders.order_shipping_address",
        "orders.order_status_history",
        "orders.order_request_item",
        "orders.order_request",
        "orders.cart_item",
        "orders.cart_abandonment_state"
    );

    private static final PostgreSQLContainer INSTANCE = start();

    private OrderRequestConfirmationTestPostgres() {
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

    static void cleanCommittedFixtures(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("set local statement_timeout = '15s'");
            jdbc.execute("truncate table " + String.join(", ", FIXTURE_TABLES));
            assertEmpty(jdbc);
        });
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/order-schema.sql");
        postgres.start();
        return postgres;
    }
}
