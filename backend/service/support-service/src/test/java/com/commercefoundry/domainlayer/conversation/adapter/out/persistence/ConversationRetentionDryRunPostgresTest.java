package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.CLOSED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static java.time.temporal.ChronoUnit.MICROS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 합성 PostgreSQL 데이터로 수동 보존 드라이런의 집계만 관측하는 테스트. */
@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
class ConversationRetentionDryRunPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    private static final Instant CUTOFF = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant BEFORE_CUTOFF = CUTOFF.minus(1, MICROS);
    private static final Instant AFTER_CUTOFF = CUTOFF.plus(1, MICROS);
    private static final List<ConversationStatus> TERMINAL_STATUSES = List.of(RESOLVED, CLOSED);

    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @Test
    void observesBoundedCountsAndKeepsTheSnapshotAcrossAnIndependentCommit() {
        var fixtureWrites = new TransactionTemplate(transactionManager);
        fixtureWrites.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        fixtureWrites.executeWithoutResult(ignored -> seedEligibilityFixtures());

        assertThat(observe(BEFORE_CUTOFF.minus(1, MICROS), 3)).isEqualTo(new Observation(0, 0, false));
        assertThat(observe(BEFORE_CUTOFF, 3)).isEqualTo(new Observation(1, 2, false));
        assertThat(observe(CUTOFF, 1)).isEqualTo(new Observation(1, 2, true));
        assertThat(observe(CUTOFF, 2)).isEqualTo(new Observation(2, 3, false));
        var baseline = new Observation(2, 3, false);
        assertThat(observe(CUTOFF, 3)).isEqualTo(baseline);
        assertThat(observe(CUTOFF, 3)).isEqualTo(baseline);
        assertThat(observe(AFTER_CUTOFF, 4)).isEqualTo(new Observation(3, 4, false));
        assertThat(observe(AFTER_CUTOFF.plus(1, MICROS), 4)).isEqualTo(new Observation(4, 5, false));

        repeatableRead().executeWithoutResult(ignored -> {
            assertThat(observe(CUTOFF, 3)).isEqualTo(baseline);
            assertThat(jdbc.queryForObject("show transaction_read_only", String.class)).isEqualTo("on");
            assertThat(jdbc.queryForObject("show transaction_isolation", String.class)).isEqualTo("repeatable read");
            fixtureWrites.executeWithoutResult(writer -> {
                conversation(80, CLOSED, 1);
                message(80, 1);
                statusChange(801, 80, HUMAN_ACTIVE, CLOSED, BEFORE_CUTOFF);
            });
            assertThat(observe(CUTOFF, 3)).isEqualTo(baseline);
        });

        assertThat(observe(CUTOFF, 3)).isEqualTo(new Observation(3, 4, false));
    }

    @Test
    void requiresAnExactPostgresCutoffAndALimitWithRoomForTheProbe() {
        assertThatIllegalArgumentException().isThrownBy(() -> observe(null, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> observe(CUTOFF.plusNanos(1), 1));
        assertThatIllegalArgumentException().isThrownBy(() -> observe(CUTOFF, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> observe(CUTOFF, -1));
        assertThatIllegalArgumentException().isThrownBy(() -> observe(CUTOFF, Integer.MAX_VALUE));
    }

    private Observation observe(Instant cutoff, int limit) {
        if (cutoff == null || cutoff.getNano() % 1_000 != 0) {
            throw new IllegalArgumentException("Cutoff must be an Instant with microsecond precision");
        }
        if (limit <= 0 || limit == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Limit must be positive with room for one probe row");
        }

        return repeatableRead().execute(ignored -> {
            // 기존 종료 상태 기록의 존재만 관측한다. ID 순서는 상한에서 선택을 일정하게 유지한다.
            var ids = entityManager.createQuery("""
                select c.id from ConversationEntity c
                where c.status in :terminalStatuses
                  and exists (
                    select 1 from ConversationEventEntity e
                    where e.conversationId = c.id
                      and e.kind = :statusChanged
                      and e.toStatus in :terminalStatuses
                      and e.occurredAt < :cutoff
                  )
                order by c.id
                """, Long.class)
                .setParameter("terminalStatuses", TERMINAL_STATUSES)
                .setParameter("statusChanged", ConversationEventKind.STATUS_CHANGED)
                .setParameter("cutoff", cutoff)
                .setMaxResults(limit + 1)
                .getResultList();
            if (ids.isEmpty()) {
                return new Observation(0, 0, false);
            }

            int conversationCount = Math.min(limit, ids.size());
            long messageCount = entityManager.createQuery("""
                select count(m) from MessageEntity m
                where m.conversationId in :conversationIds
                """, Long.class)
                .setParameter("conversationIds", ids.subList(0, conversationCount))
                .getSingleResult();
            return new Observation(conversationCount, messageCount, ids.size() > limit);
        });
    }

    private TransactionTemplate repeatableRead() {
        var read = new TransactionTemplate(transactionManager);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return read;
    }

    private void seedEligibilityFixtures() {
        conversation(50, RESOLVED, 1);
        statusChange(501, 50, HUMAN_ACTIVE, RESOLVED, BEFORE_CUTOFF);
        message(50, 1);

        // 저장 순서와 ID 순서를 다르게 두고 메시지 순번에는 간격을 둔다.
        conversation(10, CLOSED, 13);
        statusChange(101, 10, HUMAN_ACTIVE, RESOLVED, BEFORE_CUTOFF.minus(1, MICROS));
        statusChange(102, 10, RESOLVED, CLOSED, BEFORE_CUTOFF);
        message(10, 2);
        message(10, 8);

        conversation(20, RESOLVED, 1);
        statusChange(201, 20, HUMAN_ACTIVE, RESOLVED, CUTOFF);
        message(20, 1);
        conversation(30, CLOSED, 1);
        statusChange(301, 30, HUMAN_ACTIVE, CLOSED, AFTER_CUTOFF);
        message(30, 1);
        // 현재 상태와 기록이 어긋난 합성 행은 두 필터를 독립적으로 검증한다.
        conversation(40, AI_ACTIVE, 1);
        statusChange(401, 40, HUMAN_ACTIVE, RESOLVED, BEFORE_CUTOFF);
        message(40, 1);
        conversation(60, CLOSED, 1);
        message(60, 1);
        conversation(70, CLOSED, 1);
        statusChange(701, 70, WAITING_AGENT, HUMAN_ACTIVE, BEFORE_CUTOFF);
        message(70, 1);
    }

    private void conversation(long id, ConversationStatus status, long lastSeq) {
        Timestamp storedAt = Timestamp.from(CUTOFF.minusSeconds(60));
        jdbc.update("""
            insert into support.support_conversation
                (id, created_at, updated_at, channel, last_seq, locale, member_id, open_member_id, status, version)
            values (?, ?, ?, 'WEB', ?, 'KO', ?, ?, ?, 0)
            """, id, storedAt, storedAt, lastSeq, id, status.isOpen() ? id : null, status.name());
    }

    private void statusChange(long id, long conversationId, ConversationStatus from, ConversationStatus to, Instant occurredAt) {
        Timestamp storedAt = Timestamp.from(AFTER_CUTOFF);
        boolean systemClose = from == RESOLVED;
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type, actor_member_id, occurred_at, created_at, updated_at)
            values (?, ?, 'STATUS_CHANGED', ?, ?, ?, ?, ?, ?, ?)
            """, id, conversationId, from.name(), to.name(), systemClose ? "SYSTEM" : "ADMIN", systemClose ? null : conversationId,
            Timestamp.from(occurredAt), storedAt, storedAt);
    }

    private void message(long conversationId, long seq) {
        Timestamp storedAt = Timestamp.from(CUTOFF.minusSeconds(60));
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, client_message_id, status, content, created_at, updated_at)
            values (?, ?, ?, 'CUSTOMER', ?, ?, 'COMPLETED', 'fixture', ?, ?)
            """, conversationId * 100 + seq, conversationId, seq, conversationId, UUID.randomUUID().toString(), storedAt, storedAt);
    }

    private record Observation(int conversationCount, long messageCount, boolean hasMore) {
    }
}
