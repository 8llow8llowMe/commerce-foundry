package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 같은 테스트 JVM의 정산 슬라이스에서 공유한다. Testcontainers가 JVM 종료 시 컨테이너를 정리한다. */
final class SettlementTestPostgres {

    static final String RESOURCE_LOCK = "settlement-test-postgres";

    private static final List<String> TABLES = List.of(
        "settlement_mismatch_resolution", "settlement_mismatch", "pg_settlement_item", "settlement_day", "payment_cancel", "payment");
    private static final PostgreSQLContainer INSTANCE = start();

    private SettlementTestPostgres() {
    }

    static PostgreSQLContainer instance() {
        return INSTANCE;
    }

    static void assertEmpty(JdbcTemplate jdbc) {
        for (String table : TABLES) {
            assertThat(jdbc.queryForObject("select count(*) from payment." + table, Long.class))
                .as("Committed rows in payment.%s", table)
                .isZero();
        }
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/payment-schema.sql");
        postgres.start();
        return postgres;
    }
}
