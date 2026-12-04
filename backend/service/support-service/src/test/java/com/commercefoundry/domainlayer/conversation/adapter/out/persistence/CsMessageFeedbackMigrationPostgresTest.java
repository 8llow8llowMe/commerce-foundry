package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.init.ScriptStatementFailedException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 메시지 행이 있는 최소 support 스키마(support-message-ai-origin-legacy.sql)에 #472 피드백 증분 DDL 을 적용해, 기존 행을 건드리지 않고 제약 · 인덱스 · 코멘트가 붙는지 본다. */
@Testcontainers
@EnabledWithDockerOrOnCi
class CsMessageFeedbackMigrationPostgresTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    private static final String DELTA = "ddl/support-cs-message-feedback.sql";

    @Test
    void createsTheFeedbackTableWithoutTouchingExistingRowsAndRefusesARerun() {
        var database = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(database);
        new ResourceDatabasePopulator(new ClassPathResource("ddl/support-message-ai-origin-legacy.sql")).execute(database);
        insertMessage(jdbc, 11, 101L, null, "00000000-0000-0000-0000-000000000001");
        insertMessage(jdbc, 12, null, 102L, "00000000-0000-0000-0000-000000000002");
        var original = messages(jdbc);

        new ResourceDatabasePopulator(new ClassPathResource(DELTA)).execute(database);

        assertThat(messages(jdbc)).isEqualTo(original);
        assertThat(jdbc.queryForList("""
            select con.conname from pg_constraint con
            where con.conrelid = 'support.support_cs_message_feedback'::regclass order by 1
            """, String.class)).containsExactly(
            "ck_support_cs_message_feedback_state",
            "support_cs_message_feedback_pkey",
            "support_cs_message_feedback_reason_check",
            "uk_support_cs_message_feedback_message_id_reviewer_member_id");
        assertThat(jdbc.queryForObject("""
            select indexdef from pg_indexes where schemaname = 'support' and indexname = 'idx_support_cs_message_feedback_created_at_id'
            """, String.class)).endsWith("(created_at, id)");
        assertThat(jdbc.queryForObject("""
            select col_description(attrelid, attnum) from pg_attribute
            where attrelid = 'support.support_cs_message_feedback'::regclass and attname = 'reviewer_member_id'
            """, String.class)).isEqualTo("피드백 작성 운영자 아이디 (외부 FK: auth-service member.id)");

        insertFeedback(jdbc, 21, 11, "NO_EVIDENCE");
        assertThatThrownBy(() -> insertFeedback(jdbc, 22, 11, "WRONG_ANSWER"))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasMessageContaining("uk_support_cs_message_feedback_message_id_reviewer_member_id");
        assertThatThrownBy(() -> insertFeedback(jdbc, 23, 12, "OTHER"))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("support_cs_message_feedback_reason_check");

        // 재실행은 테이블이 있어 실패하고, 이미 들어간 행은 그대로다
        assertThatThrownBy(() -> new ResourceDatabasePopulator(new ClassPathResource(DELTA)).execute(database))
            .isInstanceOf(ScriptStatementFailedException.class);
        assertThat(jdbc.queryForObject("select count(*) from support.support_cs_message_feedback", Long.class)).isEqualTo(1L);
        assertThat(messages(jdbc)).isEqualTo(original);
    }

    private static List<Map<String, Object>> messages(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
            select id, author_type, author_member_id, author_guest_session_id, client_message_id, content
            from support.support_message order by id
            """);
    }

    private static void insertMessage(JdbcTemplate jdbc, long id, Long member, Long guest, String key) {
        jdbc.update("""
            insert into support.support_message
              (id, conversation_id, seq, author_type, author_member_id, author_guest_session_id, status, client_message_id, content, created_at, updated_at)
            values (?, 1, ?, 'CUSTOMER', ?, ?, 'COMPLETED', ?, '합성 메시지', current_timestamp, current_timestamp)
            """, id, id, member, guest, key);
    }

    private static void insertFeedback(JdbcTemplate jdbc, long id, long messageId, String reason) {
        jdbc.update("""
            insert into support.support_cs_message_feedback
              (id, created_at, updated_at, conversation_id, masked_memo, message_id, reason, reviewer_member_id)
            values (?, current_timestamp, current_timestamp, 1, null, ?, ?, 41)
            """, id, messageId, reason);
    }
}
