package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 메시지 저장·조회 시험의 PostgreSQL을 같은 테스트 JVM에서 유지한다.
 * 각 시험 클래스가 커밋한 행은 클래스 종료 시 정리하고 컨테이너는 JVM 종료 시 Testcontainers가 정리한다.
 */
final class SupportMessageTestPostgres {

    static final String RESOURCE_LOCK = "support-message-postgres";

    private static final List<String> COMMITTED_TABLES = List.of(
        "support.support_conversation_event",
        "support.support_message",
        "support.support_conversation",
        "support.support_guest_session",
        "support.knowledge_revision",
        "support.knowledge_document"
    );

    private static final PostgreSQLContainer INSTANCE = start();

    private SupportMessageTestPostgres() {
    }

    static PostgreSQLContainer instance() {
        return INSTANCE;
    }

    static void assertEmpty(JdbcTemplate jdbc) {
        for (String table : COMMITTED_TABLES) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Long.class))
                .as("Committed rows in %s at class start", table)
                .isZero();
        }
    }

    static void clearCommittedRows(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            for (String table : COMMITTED_TABLES) {
                jdbc.update("delete from " + table);
            }
        });
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/support-schema.sql");
        postgres.start();
        return postgres;
    }
}
