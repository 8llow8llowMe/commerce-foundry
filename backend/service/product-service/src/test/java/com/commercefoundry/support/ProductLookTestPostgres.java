package com.commercefoundry.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 같은 테스트 JVM에서 룩 저장소와 어드민 동시성 테스트가 공유하는 PostgreSQL. */
public final class ProductLookTestPostgres {

    public static final String RESOURCE_LOCK = "product-look-postgres";
    public static final long PRODUCT_ID = 700L;

    // 스키마 스냅숏은 룩과 아이템을 시드하지 않는다. 자식 테이블부터 정리한다.
    private static final List<String> LOOK_TABLES = List.of("product.look_item", "product.look");

    // 서로 다른 Spring 컨텍스트가 사용하며, Testcontainers가 테스트 JVM 종료 시 정리한다.
    private static final PostgreSQLContainer POSTGRES = start();

    private ProductLookTestPostgres() {
    }

    public static PostgreSQLContainer container() {
        return POSTGRES;
    }

    public static void assertNoCommittedFixtures(JdbcTemplate jdbc) {
        for (String table : LOOK_TABLES) {
            assertThat(jdbc.queryForObject("select exists (select 1 from " + table + ")", Boolean.class))
                .as("Committed look fixtures in %s", table)
                .isFalse();
        }
        assertThat(jdbc.queryForObject("select exists (select 1 from product.product where id = ?)", Boolean.class, PRODUCT_ID))
            .as("Committed look product fixture with ID %s", PRODUCT_ID)
            .isFalse();
    }

    public static void cleanCommittedFixtures(JdbcTemplate jdbc) {
        for (String table : LOOK_TABLES) {
            jdbc.update("delete from " + table);
        }
        jdbc.update("delete from product.product where id = ?", PRODUCT_ID);
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");
        postgres.start();
        return postgres;
    }
}
