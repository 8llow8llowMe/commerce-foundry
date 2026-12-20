package com.commercefoundry.global.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 아웃박스와 처리 이벤트 저장소 시험이 같은 JVM에서 사용하는 PostgreSQL. */
final class ProductMessagingTestPostgres {

    static final String RESOURCE_LOCK = "product-messaging-postgres";

    // Testcontainers가 JVM 종료 시 정리할 때까지 두 Spring 컨텍스트에서 재사용한다.
    private static final PostgreSQLContainer POSTGRES = start();

    private ProductMessagingTestPostgres() {
    }

    static PostgreSQLContainer container() {
        return POSTGRES;
    }

    static void assertNoCommittedFixtures(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("select count(*) from product.outbox", Long.class))
            .as("커밋된 아웃박스 시험 데이터")
            .isZero();
        assertThat(jdbc.queryForObject("select count(*) from product.processed_event", Long.class))
            .as("커밋된 처리 이벤트 시험 데이터")
            .isZero();
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/product-schema.sql");
        postgres.start();
        return postgres;
    }
}
