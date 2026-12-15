package com.commercefoundry.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 같은 테스트 JVM에서 상품 사이즈표 저장소·리비전 동시성 테스트가 공유하는 PostgreSQL. */
public final class ProductSizeChartTestPostgres {

    public static final String RESOURCE_LOCK = "product-size-chart-postgres";

    // 이 컨테이너에 시드 데이터가 없는 사이즈표 테이블 다섯 개를 자식부터 정리한다.
    private static final List<String> SIZE_CHART_TABLES = List.of(
        "product.product_size_cell",
        "product.product_size_row",
        "product.product_size_chart",
        "product.size_chart_template_column",
        "product.size_chart_template"
    );

    // 서로 다른 Spring 컨텍스트가 사용하며, Testcontainers가 테스트 JVM 종료 시 정리한다.
    private static final PostgreSQLContainer POSTGRES = start();

    private ProductSizeChartTestPostgres() {
    }

    public static PostgreSQLContainer container() {
        return POSTGRES;
    }

    public static void assertNoCommittedFixtures(JdbcTemplate jdbc) {
        for (String table : SIZE_CHART_TABLES) {
            assertThat(jdbc.queryForObject("select exists (select 1 from " + table + ")", Boolean.class))
                .as("Committed size chart fixtures in %s", table)
                .isFalse();
        }
    }

    public static void cleanCommittedFixtures(JdbcTemplate jdbc) {
        for (String table : SIZE_CHART_TABLES) {
            jdbc.update("delete from " + table);
        }
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");
        postgres.start();
        return postgres;
    }
}
