package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.init.ScriptStatementFailedException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 메시지 행이 있는 최소 support 스키마(support-message-ai-origin-legacy.sql)에 #470 보류 증분 DDL 을 적용해, 기존 행을 건드리지 않고 스냅숏과 같은 테이블이 생기는지 본다. */
@Testcontainers
@EnabledWithDockerOrOnCi
class ConversationRetentionHoldMigrationPostgresTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    private static final String DELTA = "ddl/support-conversation-retention-hold.sql";
    private static final Instant PLACED_AT = Instant.parse("2026-12-30T03:00:00Z");
    private static DriverManagerDataSource database;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void applyDelta() {
        database = database(POSTGRES.getDatabaseName());
        jdbc = new JdbcTemplate(database);
        run(database, "ddl/support-message-ai-origin-legacy.sql");
        jdbc.update("""
            insert into support.support_message
              (id, conversation_id, seq, author_type, author_member_id, status, client_message_id, content, created_at, updated_at)
            values (11, 1, 1, 'CUSTOMER', 101, 'COMPLETED', '00000000-0000-0000-0000-000000000001', '합성 메시지', current_timestamp, current_timestamp)
            """);
        var original = messages();

        run(database, DELTA);

        assertThat(messages()).isEqualTo(original);
    }

    @BeforeEach
    void clear() {
        jdbc.update("delete from support.support_conversation_retention_hold");
    }

    @Test
    @DisplayName("증분 DDL 로 만든 테이블은 칸 · 제약 · 인덱스 · 코멘트가 스냅숏과 같다")
    void matchesTheSnapshot() {
        jdbc.execute("create database snapshot");
        var snapshot = database("snapshot");
        run(snapshot, "ddl/support-schema.sql");

        var actual = shape(jdbc);

        assertThat(actual).hasSizeGreaterThan(20).isEqualTo(shape(new JdbcTemplate(snapshot)));
        assertThat(actual).anySatisfy(line -> assertThat(line).startsWith("constraint uk_support_conversation_retention_hold_active_conversation_id "))
            .anySatisfy(line -> assertThat(line).startsWith("constraint ck_support_conversation_retention_hold_state "))
            .anySatisfy(line -> assertThat(line).startsWith("index idx_support_conversation_retention_hold_conversation_id_id ").endsWith("(conversation_id, id)"));
    }

    @Test
    @DisplayName("다시 실행하면 테이블이 있어 실패하고, 들어간 보류는 그대로다")
    void refusesARerun() {
        insert(1, 101L, 101, "LEGAL_REQUEST", null, null, null);

        assertThatThrownBy(() -> run(database, DELTA)).isInstanceOf(ScriptStatementFailedException.class);

        assertThat(jdbc.queryForObject("select count(*) from support.support_conversation_retention_hold", Long.class)).isEqualTo(1L);
    }

    @Test
    @DisplayName("걸린 보류는 대화마다 하나이고, 푼 보류는 여러 번 남는다")
    void oneActiveHoldPerConversation() {
        insert(1, null, 101, "CUSTOMER_DISPUTE", "REASON_ENDED", 98L, PLACED_AT);
        insert(2, null, 101, "CUSTOMER_DISPUTE", "PLACED_BY_MISTAKE", 98L, PLACED_AT.plusSeconds(1));
        insert(3, 101L, 101, "PAYMENT_DISPUTE", null, null, null);
        insert(4, 102L, 102, "INCIDENT_INVESTIGATION", null, null, null);

        assertThatThrownBy(() -> insert(5, 101L, 101, "LEGAL_REQUEST", null, null, null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uk_support_conversation_retention_hold_active_conversation_id");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
        "0, 101, 101, LEGAL_REQUEST, -, -, -",
        "1, 0, 0, LEGAL_REQUEST, -, -, -",
        // 정리가 보는 칸이 다른 대화를 가리키거나, 걸린 표시도 해제 기록도 없다
        "1, 102, 101, LEGAL_REQUEST, -, -, -",
        "1, -, 101, LEGAL_REQUEST, -, -, -",
        // 해제 세 칸은 함께 있거나 함께 없고, 걸린 채로 해제 기록을 가질 수 없다
        "1, 101, 101, LEGAL_REQUEST, REASON_ENDED, 98, 0",
        "1, 101, 101, LEGAL_REQUEST, -, 98, -",
        "1, -, 101, LEGAL_REQUEST, -, 98, 0",
        "1, -, 101, LEGAL_REQUEST, REASON_ENDED, -, 0",
        "1, -, 101, LEGAL_REQUEST, REASON_ENDED, 98, -",
        "1, -, 101, LEGAL_REQUEST, REASON_ENDED, 0, 0",
        "1, -, 101, LEGAL_REQUEST, REASON_ENDED, 98, -1"
    })
    @DisplayName("걸린 표시와 해제 기록이 어긋난 행은 저장되지 않는다")
    void rejectsInconsistentRows(long id, Long activeConversationId, long conversationId, String reason, String releaseReason, Long releasedBy, Long releasedAfter) {
        assertThatThrownBy(() -> insert(id, activeConversationId, conversationId, reason, releaseReason, releasedBy,
            releasedAfter == null ? null : PLACED_AT.plusSeconds(releasedAfter)))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_conversation_retention_hold_state");
    }

    @Test
    @DisplayName("사유는 고정 코드만 저장된다")
    void rejectsUnknownReasons() {
        assertThatThrownBy(() -> insert(1, 101L, 101, "OTHER", null, null, null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("support_conversation_retention_hold_reason_check");
        assertThatThrownBy(() -> insert(1, null, 101, "LEGAL_REQUEST", "OTHER", 98L, PLACED_AT))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("support_conversation_retention_hold_release_reason_check");
    }

    private static DriverManagerDataSource database(String name) {
        String url = POSTGRES.getJdbcUrl().replaceFirst("/" + POSTGRES.getDatabaseName() + "(?=\\?|$)", "/" + name);
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void run(DriverManagerDataSource target, String script) {
        new ResourceDatabasePopulator(new ClassPathResource(script)).execute(target);
    }

    private static List<Map<String, Object>> messages() {
        return jdbc.queryForList("select * from support.support_message order by id");
    }

    /** 칸(형 · null 여부 · 코멘트) · 제약 · 인덱스 · 테이블 코멘트를 한 줄씩. */
    private static List<String> shape(JdbcTemplate target) {
        return target.queryForList("""
            with hold as (select 'support.support_conversation_retention_hold'::regclass as oid)
            select 'table ' || obj_description(hold.oid, 'pg_class') from hold
            union all
            select 'column ' || a.attname || ' ' || format_type(a.atttypid, a.atttypmod) || ' ' || a.attnotnull || ' ' || coalesce(col_description(a.attrelid, a.attnum), '-')
            from pg_attribute a join hold on a.attrelid = hold.oid where a.attnum > 0 and not a.attisdropped
            union all
            select 'constraint ' || c.conname || ' ' || pg_get_constraintdef(c.oid) from pg_constraint c join hold on c.conrelid = hold.oid
            union all
            select 'index ' || indexname || ' ' || indexdef from pg_indexes where schemaname = 'support' and tablename = 'support_conversation_retention_hold'
            order by 1
            """, String.class);
    }

    private static void insert(long id, Long activeConversationId, long conversationId, String reason, String releaseReason, Long releasedBy, Instant releasedAt) {
        jdbc.update("""
            insert into support.support_conversation_retention_hold
              (id, active_conversation_id, conversation_id, reason, placed_by_member_id, placed_at, release_reason, released_by_member_id, released_at,
               version, created_at, updated_at)
            values (?, ?, ?, ?, 99, ?, ?, ?, ?, 0, current_timestamp, current_timestamp)
            """, id, activeConversationId, conversationId, reason, Timestamp.from(PLACED_AT), releaseReason, releasedBy,
            releasedAt == null ? null : Timestamp.from(releasedAt));
    }
}
