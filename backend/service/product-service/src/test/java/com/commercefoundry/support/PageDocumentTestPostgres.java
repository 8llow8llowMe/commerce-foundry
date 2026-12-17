package com.commercefoundry.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 같은 테스트 JVM에서 페이지 문서 영속성·관리자 흐름 테스트가 공유하는 PostgreSQL. */
public final class PageDocumentTestPostgres {

    public static final String RESOURCE_LOCK = "page-document-postgres";

    public static final long PRODUCT = 9007199254740993L;
    public static final long LOOK = 9007199254740994L;
    public static final long DELETED_PRODUCT = 9007199254740995L;
    public static final long DISAPPEARING_PRODUCT = PRODUCT + 10;

    // 스키마 스냅숏은 페이지 문서 행을 시드하지 않는다. 자식 테이블을 먼저 정리한다.
    private static final List<String> DOCUMENT_TABLES = List.of(
        "product.page_document_version_asset",
        "product.page_document_asset",
        "product.page_document_publication",
        "product.page_document_version",
        "product.page_document"
    );

    // Testcontainers가 JVM 종료 후 정리할 때까지 네 Spring 컨텍스트(영속성 · 관리자 흐름 · 스키마 2 이미지 자산 · 이미지 업로드)에서 연결을 유지한다.
    private static final PostgreSQLContainer POSTGRES = start();

    private PageDocumentTestPostgres() {
    }

    public static PostgreSQLContainer container() {
        return POSTGRES;
    }

    public static void assertNoCommittedFixtures(JdbcTemplate jdbc) {
        for (String table : DOCUMENT_TABLES) {
            assertThat(jdbc.queryForObject("select exists (select 1 from " + table + ")", Boolean.class))
                .as("Committed page document fixtures in %s at the class boundary", table)
                .isFalse();
        }
        assertThat(jdbc.queryForObject("select exists (select 1 from product.look where id = ?)", Boolean.class, LOOK))
            .as("Committed page document look fixture at the class boundary")
            .isFalse();
        assertThat(jdbc.queryForObject("select exists (select 1 from product.product where id in (?, ?, ?))", Boolean.class,
            PRODUCT, DELETED_PRODUCT, DISAPPEARING_PRODUCT))
            .as("Committed page document product fixtures at the class boundary")
            .isFalse();
    }

    public static void cleanCommittedFixtures(JdbcTemplate jdbc) {
        for (String table : DOCUMENT_TABLES) {
            jdbc.update("delete from " + table);
        }
        jdbc.update("delete from product.look where id = ?", LOOK);
        jdbc.update("delete from product.product where id in (?, ?, ?)", PRODUCT, DELETED_PRODUCT, DISAPPEARING_PRODUCT);
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");
        postgres.start();
        return postgres;
    }
}
