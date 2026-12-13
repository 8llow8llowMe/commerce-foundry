package com.commercefoundry.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 카테고리와 전시 섹션 저장소 테스트가 같은 JVM에서 사용하는 PostgreSQL. */
public final class ProductCatalogRepositoryTestPostgres {

    public static final String RESOURCE_LOCK = "product-catalog-repository-postgres";

    // Testcontainers가 JVM 종료 후 정리할 때까지 두 Spring 컨텍스트에서 같은 컨테이너를 사용한다.
    private static final PostgreSQLContainer POSTGRES = start();

    private ProductCatalogRepositoryTestPostgres() {
    }

    public static PostgreSQLContainer container() {
        return POSTGRES;
    }

    public static void assertFixturesRolledBack(JdbcTemplate jdbcTemplate) {
        assertThat(jdbcTemplate.queryForObject("select count(*) from product.category", Long.class))
            .as("카테고리 테스트 데이터")
            .isZero();
        assertThat(jdbcTemplate.queryForObject("select count(*) from product.display_section", Long.class))
            .as("전시 섹션 테스트 데이터")
            .isZero();
        assertThat(jdbcTemplate.queryForObject("select count(*) from product.display_item", Long.class))
            .as("전시 아이템 테스트 데이터")
            .isZero();
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");
        postgres.start();
        return postgres;
    }
}
