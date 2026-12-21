package com.commercefoundry.domainlayer.productdraft;

import static org.assertj.core.api.Assertions.assertThat;

import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 같은 테스트 JVM에서 상품 초안 저장소·생성 게이트·결과 새로고침 테스트가 공유하는 PostgreSQL. */
public final class ProductDraftTestPostgres {

    public static final String RESOURCE_LOCK = "product-draft-postgres";

    // Testcontainers가 JVM 종료 후 정리할 때까지 세 Spring 컨텍스트에서 연결을 유지한다.
    private static final PostgreSQLContainer POSTGRES = start();

    private ProductDraftTestPostgres() {
    }

    public static PostgreSQLContainer container() {
        return POSTGRES;
    }

    public static void assertNoCommittedFixtures(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("select count(*) from product.product_draft", Long.class))
            .as("커밋된 상품 초안 테스트 데이터")
            .isZero();
        assertThat(jdbc.queryForObject("select count(*) from product.product_draft_generation_gate", Long.class))
            .as("커밋된 상품 초안 생성 게이트 테스트 데이터")
            .isZero();
    }

    public static void cleanCommittedDrafts(JdbcTemplate jdbc) {
        // 전용 테스트 DB에서 게이트·새로고침 테스트가 커밋하는 초안의 최초 요청자는 11이다.
        // 거절하거나 새 회차를 시작해도 최초 요청자는 그대로다.
        jdbc.update("delete from product.product_draft where requested_by_member_id = ?", 11L);
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");
        postgres.start();
        return postgres;
    }
}
