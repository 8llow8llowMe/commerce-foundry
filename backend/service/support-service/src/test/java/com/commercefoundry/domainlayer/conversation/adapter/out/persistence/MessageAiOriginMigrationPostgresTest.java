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

        new ResourceDatabasePopulator(new ClassPathResource("ddl/support-message-faq-evidence.sql")).execute(database);
        assertThat(jdbc.queryForObject("""
            select count(*) from support.support_message where knowledge_document_id is null and knowledge_revision_number is null
            """, Long.class)).isEqualTo(5L);
        assertThat(jdbc.queryForList("""
            select id, author_type, author_member_id, author_guest_session_id, client_message_id, content
            from support.support_message where author_type <> 'AI' order by id
            """)).isEqualTo(original);

        insertFaqEvidence(jdbc, 30, "AI", null, null, null, 13L, 91L, 1);
        assertThat(jdbc.queryForObject("select knowledge_document_id from support.support_message where id = 30", Long.class)).isEqualTo(91L);
        assertThat(jdbc.queryForObject("select knowledge_revision_number from support.support_message where id = 30", Integer.class)).isEqualTo(1);
        assertThatThrownBy(() -> insertFaqEvidence(jdbc, 31, "AI", null, null, null, 14L, 91L, null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_faq_evidence");
        assertThatThrownBy(() -> insertFaqEvidence(jdbc, 32, "AI", null, null, null, 15L, null, 1))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_faq_evidence");
        assertThatThrownBy(() -> insertFaqEvidence(jdbc, 33, "AI", null, null, null, 16L, 91L, 0))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_faq_evidence");
        assertThatThrownBy(() -> insertFaqEvidence(jdbc, 34, "CUSTOMER", 101L, null, "00000000-0000-0000-0000-000000000004", null, 91L, 1))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_faq_evidence");

        new ResourceDatabasePopulator(new ClassPathResource("ddl/support-message-shipment-answer.sql")).execute(database);
        assertThat(jdbc.queryForList("select shipment_answer from support.support_message order by id", Boolean.class))
            .hasSize(6).allMatch(value -> !value);
        assertThat(jdbc.update("update support.support_message set shipment_answer = true where id = 20")).isOne();
        assertThat(jdbc.queryForObject("select shipment_answer from support.support_message where id = 20", Boolean.class)).isTrue();
        assertThatThrownBy(() -> jdbc.update("update support.support_message set shipment_answer = true where id = 11"))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_shipment_answer");
        assertThatThrownBy(() -> jdbc.update("update support.support_message set shipment_answer = true where id = 30"))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_shipment_answer");

        new ResourceDatabasePopulator(new ClassPathResource("ddl/support-message-catalog-evidence.sql")).execute(database);
        assertThat(jdbc.queryForObject("""
            select count(*) from support.support_message where catalog_source_id is null and catalog_evidence_hash is null
            """, Long.class)).isEqualTo(6L);
        String source = "public-product:9007199254740993";
        String hash = "ab".repeat(32);
        assertThat(updateCatalogEvidence(jdbc, 21, source, hash)).isOne();
        // 고객 행 · 배송 답변 · FAQ 근거 답변 · 한쪽만 있는 근거는 거절한다
        for (long id : new long[] {11, 20, 30}) {
            assertThatThrownBy(() -> updateCatalogEvidence(jdbc, id, source, hash))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_catalog_evidence");
        }
        assertThatThrownBy(() -> updateCatalogEvidence(jdbc, 21, source, null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_catalog_evidence");
        assertThatThrownBy(() -> updateCatalogEvidence(jdbc, 21, source, hash.substring(1)))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_catalog_evidence");
        assertThatThrownBy(() -> updateCatalogEvidence(jdbc, 21, null, hash))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_message_catalog_evidence");
    }

    private static int updateCatalogEvidence(JdbcTemplate jdbc, long id, String source, String hash) {
        return jdbc.update("update support.support_message set catalog_source_id = ?, catalog_evidence_hash = ? where id = ?", source, hash, id);
    }

    private static void insertFaqEvidence(
        JdbcTemplate jdbc, long id, String author, Long member, Long guest, String key, Long source, Long document, Integer revision
    ) {
        jdbc.update("""
            insert into support.support_message
              (id, conversation_id, seq, author_type, author_member_id, author_guest_session_id, status, client_message_id, content,
               created_at, updated_at, source_customer_message_id, knowledge_document_id, knowledge_revision_number)
            values (?, 1, ?, ?, ?, ?, 'COMPLETED', ?, '합성 답변', current_timestamp, current_timestamp, ?, ?, ?)
            """, id, id, author, member, guest, key, source, document, revision);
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
