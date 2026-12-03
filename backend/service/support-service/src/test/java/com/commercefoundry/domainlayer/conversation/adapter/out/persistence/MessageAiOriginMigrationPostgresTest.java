package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 기존 PostgreSQL 17 메시지 행에 운영 증분 DDL을 적용해 작성자와 멱등 제약을 검증한다. */
@Testcontainers
@EnabledWithDockerOrOnCi
class MessageAiOriginMigrationPostgresTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    private static final String MEMBER_KEY = "00000000-0000-0000-0000-000000000001";
    private static final String GUEST_KEY = "00000000-0000-0000-0000-000000000002";
    private static final String AGENT_KEY = "00000000-0000-0000-0000-000000000003";

    @Test
    void appliesTheDeltaToExistingHumanRowsAndSeparatesAiRequestKeys() {
        var database = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(database);
        new ResourceDatabasePopulator(new ClassPathResource("ddl/support-message-ai-origin-legacy.sql")).execute(database);
        insertLegacy(jdbc, 11, "CUSTOMER", 101L, null, MEMBER_KEY);
        insertLegacy(jdbc, 12, "CUSTOMER", null, 102L, GUEST_KEY);
        insertLegacy(jdbc, 13, "AGENT", 103L, null, AGENT_KEY);
        var original = jdbc.queryForList("""
            select id, author_type, author_member_id, author_guest_session_id, client_message_id, content
            from support.support_message order by id
            """);

        new ResourceDatabasePopulator(new ClassPathResource("ddl/support-message-ai-origin.sql")).execute(database);

        assertThat(jdbc.queryForList("""
            select id, author_type, author_member_id, author_guest_session_id, client_message_id, content
            from support.support_message order by id
            """)).isEqualTo(original);
        assertThat(jdbc.queryForObject("select count(*) from support.support_message where source_customer_message_id is null", Long.class))
            .isEqualTo(3L);

        insertWithOrigin(jdbc, 20, "AI", null, null, null, 11L);
        insertWithOrigin(jdbc, 21, "AI", null, null, null, 12L);
        assertThat(jdbc.queryForList("""
            select source_customer_message_id from support.support_message where author_type = 'AI' order by seq
            """, Long.class)).containsExactly(11L, 12L);

        assertThatThrownBy(() -> insertWithOrigin(jdbc, 22, "AI", null, null, null, 11L))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasMessageContaining("uk_support_message_conversation_id_source");
        assertThatThrownBy(() -> insertWithOrigin(jdbc, 23, "AI", null, null, null, null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_state");
        assertThatThrownBy(() -> insertWithOrigin(jdbc, 24, "AI", 101L, null, null, 14L))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_state");
        assertThatThrownBy(() -> insertWithOrigin(jdbc, 25, "CUSTOMER", 101L, null, null, null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_state");
        assertThatThrownBy(() -> insertWithOrigin(jdbc, 26, "AGENT", 103L, null, AGENT_KEY, null))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasMessageContaining("uk_support_message_conversation_id_client_message_id");
    }

    private static void insertLegacy(JdbcTemplate jdbc, long id, String author, Long member, Long guest, String key) {
        jdbc.update("""
            insert into support.support_message
              (id, conversation_id, seq, author_type, author_member_id, author_guest_session_id, status, client_message_id, content, created_at, updated_at)
            values (?, 1, ?, ?, ?, ?, 'COMPLETED', ?, '합성 메시지', current_timestamp, current_timestamp)
            """, id, id, author, member, guest, key);
    }

    private static void insertWithOrigin(JdbcTemplate jdbc, long id, String author, Long member, Long guest, String key, Long source) {
        jdbc.update("""
            insert into support.support_message
              (id, conversation_id, seq, author_type, author_member_id, author_guest_session_id, status, client_message_id, content,
               created_at, updated_at, source_customer_message_id)
            values (?, 1, ?, ?, ?, ?, 'COMPLETED', ?, '합성 메시지', current_timestamp, current_timestamp, ?)
            """, id, id, author, member, guest, key, source);
    }
}
