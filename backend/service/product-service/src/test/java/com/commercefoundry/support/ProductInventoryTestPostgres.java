package com.commercefoundry.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 같은 테스트 JVM에서 재고 설정과 재고 경보 저장소 시험이 공유하는 PostgreSQL. */
public final class ProductInventoryTestPostgres {

    public static final String RESOURCE_LOCK = "product-inventory-postgres";

    private static final List<String> INVENTORY_TABLES = List.of(
        "product.reorder_suggestion",
        "product.reorder_snapshot_state",
        "product.stock_alert_policy",
        "product.sku_reorder_setting",
        "product.stock",
        "product.sku",
        "product.product"
    );

    // 각 Spring 컨텍스트보다 오래 유지되며 Testcontainers가 JVM 종료 시 정리한다.
    private static final PostgreSQLContainer POSTGRES = start();

    private ProductInventoryTestPostgres() {
    }

    public static PostgreSQLContainer container() {
        return POSTGRES;
    }

    public static void assertNoCommittedFixtures(JdbcTemplate jdbc) {
        for (String table : INVENTORY_TABLES) {
            assertThat(jdbc.queryForObject("select exists (select 1 from " + table + ")", Boolean.class))
                .as("Committed inventory fixtures in %s", table)
                .isFalse();
        }
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");
        postgres.start();
        return postgres;
    }
}
