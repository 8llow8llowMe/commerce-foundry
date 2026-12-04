package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter.ConversationMetricsInternalPresenter;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationMetricsInfo;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMetricsInternalFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import({ConversationMetricsReadAdapter.class, ConversationMetricsProcessor.class,
    ConversationMetricsInternalFacade.class, ConversationMetricsInternalPresenter.class})
class ConversationMetricsPostgresPersistenceTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    private static final Instant FROM = Instant.parse("2026-11-29T00:00:00Z");
    private static final Instant TO = FROM.plusSeconds(3600);
    private static final Instant AS_OF = TO.plusSeconds(60);

    @Autowired ConversationMetricsProcessor metrics;
    @Autowired JdbcTemplate jdbc;
    @Autowired ConversationMetricsInternalFacade internalMetrics;

    @AfterEach
    void clearFixtures() {
        jdbc.update("delete from support.support_conversation_event");
        jdbc.update("delete from support.support_message");
        jdbc.update("delete from support.support_conversation");
    }

    @Test
    void countsFirstCustomerMessageAndAnyObservedHandoffInTheReceiptCohort() {
        conversations(1, 2, 3, 4, 5, 6);
        message(1, 1, "CUSTOMER", FROM);
        message(1, 2, "CUSTOMER", FROM);
        handoff(11, 1, FROM.minusSeconds(1));
        event(12, 1, "HANDOFF_CANCELLED", "WAITING_AGENT", "AI_ACTIVE", FROM);
        handoff(13, 1, TO);

        message(2, 1, "CUSTOMER", FROM.minusSeconds(1));
        message(2, 2, "CUSTOMER", FROM);
        handoff(21, 2, FROM);
        message(3, 1, "CUSTOMER", TO);
        handoff(41, 4, FROM);

        message(5, 1, "CUSTOMER", FROM);
        handoff(51, 5, TO);
        message(6, 1, "CUSTOMER", FROM);
        handoff(61, 6, AS_OF);
        message(7, 1, "CUSTOMER", FROM);

        assertThat(metrics.read(FROM, TO, AS_OF)).isEqualTo(new ConversationMetricsInfo(3, 2, 0, 0, 0));
        assertThat(metrics.read(FROM, TO, TO)).isEqualTo(new ConversationMetricsInfo(3, 1, 0, 0, 0));
        assertThat(metrics.read(FROM, TO, FROM)).isEqualTo(new ConversationMetricsInfo(0, 0, 0, 0, 0));
    }

    @Test
    void usesFirstTerminalTransitionIndependentlyOfReceiptAndExcludesEmptyConversations() {
        conversations(1, 2, 3, 4, 5);
        message(1, 1, "CUSTOMER", FROM.minusSeconds(60));
        message(1, 2, "AI", FROM.minusSeconds(30));
        resolve(11, 1, FROM);
        event(12, 1, "STATUS_CHANGED", "RESOLVED", "CLOSED", FROM);
        // 같은 시각의 중복 종료 진입 기록이 있어도 가장 작은 이벤트 아이디 한 건만 쓴다.
        event(13, 1, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM);

        message(2, 1, "CUSTOMER", FROM.minusSeconds(60));
        resolve(21, 2, FROM.minusSeconds(1));
        event(22, 2, "STATUS_CHANGED", "RESOLVED", "CLOSED", FROM.plusSeconds(1));

        event(31, 3, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM);
        message(4, 1, "CUSTOMER", FROM.minusSeconds(1));
        event(41, 4, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM);
        message(5, 1, "CUSTOMER", FROM.minusSeconds(1));
        event(51, 5, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", TO);

        var report = metrics.read(FROM, TO, AS_OF);
        assertThat(report).isEqualTo(new ConversationMetricsInfo(0, 0, 1, 1, 1));
        assertThat(report.terminalCount()).isEqualTo(2);
        assertThat(metrics.read(FROM, AS_OF, TO)).isEqualTo(report);
    }

    @Test
    void limitsUnconfirmedCandidatesToResolvedAiAnswersWithoutAnObservedAgentMessage() {
        conversations(1, 2, 3, 4);
        Instant terminalAt = FROM.plusSeconds(10);
        for (long conversationId = 1; conversationId <= 4; conversationId++) {
            message(conversationId, 1, "CUSTOMER", FROM);
        }
        message(1, 2, "AI", terminalAt);
        resolve(11, 1, terminalAt);
        message(2, 2, "AI", FROM);
        // 종료 요청이 시각을 먼저 읽더라도 그 뒤에 커밋한 실제 상담원 답변은 후보에서 제외한다.
        message(2, 3, "AGENT", terminalAt.plusSeconds(1));
        resolve(21, 2, terminalAt);
        message(3, 2, "AI", terminalAt.plusSeconds(1));
        resolve(31, 3, terminalAt);
        message(4, 2, "AI", FROM);
        event(41, 4, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", terminalAt);

        assertThat(metrics.read(FROM, TO, AS_OF)).isEqualTo(new ConversationMetricsInfo(4, 0, 3, 1, 1));
        assertThat(metrics.read(FROM, TO, terminalAt.plusSeconds(1))).isEqualTo(new ConversationMetricsInfo(4, 0, 3, 1, 2));
    }

    @Test
    void internalReadPreservesHalfOpenNanosecondBoundsWithPostgresTimestamps() {
        conversations(1);
        message(1, 1, "CUSTOMER", FROM);
        handoff(11, 1, FROM);
        Instant afterEvent = FROM.plusNanos(100);

        var included = internalMetrics.read(FROM.minusSeconds(1), afterEvent, afterEvent);
        assertThat(included.receivedCount()).isEqualTo(1);
        assertThat(included.handoffRequestedCount()).isEqualTo(1);
        assertThat(included.asOf()).isEqualTo(afterEvent);
        assertThat(internalMetrics.read(afterEvent, TO, AS_OF).receivedCount()).isZero();
    }

    @Test
    void rejectsEmptyOrReversedQueryWindows() {
        assertThatIllegalArgumentException().isThrownBy(() -> metrics.read(FROM, FROM, AS_OF));
        assertThatIllegalArgumentException().isThrownBy(() -> metrics.read(TO, FROM, AS_OF));
    }

    private void conversations(long... ids) {
        // 현재 대화 상태를 AI_ACTIVE로 두어 집계가 이전 전이 기록을 읽는지 확인한다.
        for (long id : ids) {
            jdbc.update("""
                insert into support.support_conversation
                    (id, created_at, updated_at, channel, last_seq, locale, member_id, open_member_id, status, version)
                values (?, ?, ?, 'WEB', 0, 'KO', ?, ?, 'AI_ACTIVE', 0)
                """, id, Timestamp.from(FROM), Timestamp.from(FROM), id, id);
        }
    }

    private void message(long conversationId, long seq, String author, Instant createdAt) {
        boolean isAi = "AI".equals(author);
        long id = conversationId * 100 + seq;
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, client_message_id,
                 source_customer_message_id, status, content, created_at, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, 'COMPLETED', 'fixture', ?, ?)
            """, id, conversationId, seq, author, isAi ? null : conversationId, isAi ? null : UUID.randomUUID().toString(),
            isAi ? conversationId * 100 + 1 : null, Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private void handoff(long id, long conversationId, Instant occurredAt) {
        event(id, conversationId, "HANDOFF_REQUESTED", "AI_ACTIVE", "WAITING_AGENT", occurredAt);
    }

    private void resolve(long id, long conversationId, Instant occurredAt) {
        event(id, conversationId, "STATUS_CHANGED", "HUMAN_ACTIVE", "RESOLVED", occurredAt);
    }

    private void event(long id, long conversationId, String kind, String fromStatus, String toStatus, Instant occurredAt) {
        boolean isStatusChange = "STATUS_CHANGED".equals(kind);
        String reason = "HANDOFF_REQUESTED".equals(kind) ? "CUSTOMER_REQUEST" : null;
        Timestamp storedAt = Timestamp.from(occurredAt.plusSeconds(1));
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type,
                 actor_member_id, reason, occurred_at, created_at, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, id, conversationId, kind, fromStatus, toStatus, isStatusChange ? "ADMIN" : "CUSTOMER",
            conversationId, reason, Timestamp.from(occurredAt), storedAt, storedAt);
    }
}
