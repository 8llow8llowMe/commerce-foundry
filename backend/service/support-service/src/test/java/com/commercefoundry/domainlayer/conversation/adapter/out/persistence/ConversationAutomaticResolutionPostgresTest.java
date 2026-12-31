package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionObservationProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolutionCounts;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 자동 해결률의 분모 · 분자를 실제 질의로 본다 (#1783). 날짜 판정과 상태는 {@code ConversationAutomaticResolutionProcessorTest} 가 본다. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(SupportMessageTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import({ConversationMetricsReadAdapter.class, ConversationAutomaticResolutionObservationProcessor.class})
class ConversationAutomaticResolutionPostgresTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = SupportMessageTestPostgres.instance();

    /** 서울 2026-12-01 */
    private static final Instant DAY_START = Instant.parse("2026-11-30T15:00:00Z");
    private static final Instant DAY_END = DAY_START.plus(1, ChronoUnit.DAYS);
    private static final Instant TERMINAL = DAY_START.plusSeconds(3600);
    private static final Instant AS_OF = DAY_END.plus(1, ChronoUnit.DAYS);

    @Autowired ConversationAutomaticResolutionObservationProcessor observation;
    @Autowired JdbcTemplate jdbc;

    @BeforeAll
    static void verifySharedDatabaseIsEmpty(@Autowired JdbcTemplate jdbc) {
        SupportMessageTestPostgres.assertEmpty(jdbc);
    }

    @AfterAll
    static void clearCommittedRows(@Autowired JdbcTemplate jdbc, @Autowired PlatformTransactionManager transactionManager) {
        SupportMessageTestPostgres.clearCommittedRows(jdbc, transactionManager);
    }

    @AfterEach
    void clearFixtures() {
        jdbc.update("delete from support.support_conversation_event");
        jdbc.update("delete from support.support_message");
        jdbc.update("delete from support.support_conversation");
    }

    @Test
    void countsOnlyCustomerConfirmedAiAnswersAgainstEveryMaturedTerminal() {
        // 분자: 회원 · 비회원의 게시 근거 답변 확인, 회원 배송 답변 확인
        conversation(1, false, 2, Answer.FAQ);
        terminal(1, "AI_ACTIVE", "RESOLVED", "CUSTOMER", TERMINAL);
        event(1001, 1, "RESOLVED", "CLOSED", "SYSTEM", TERMINAL.plusSeconds(60)); // 뒤의 시스템 종료는 첫 종료가 아니다
        conversation(2, true, 2, Answer.FAQ);
        terminal(2, "AI_ACTIVE", "RESOLVED", "GUEST", TERMINAL);
        conversation(3, false, 2, Answer.SHIPMENT);
        terminal(3, "AI_ACTIVE", "RESOLVED", "CUSTOMER", TERMINAL);

        // 공개 상품 근거 답변(#222) 확인도 회원 · 비회원 모두 분자다
        conversation(12, false, 2, Answer.CATALOG);
        terminal(12, "AI_ACTIVE", "RESOLVED", "CUSTOMER", TERMINAL);
        conversation(13, true, 2, Answer.CATALOG);
        terminal(13, "AI_ACTIVE", "RESOLVED", "GUEST", TERMINAL);

        // 분모에만: 운영자 해결 · 운영자 종료 · 이탈성 종료
        conversation(4, false, 2, Answer.FAQ);
        terminal(4, "HUMAN_ACTIVE", "RESOLVED", "ADMIN", TERMINAL);
        conversation(5, false, 2, Answer.FAQ);
        terminal(5, "WAITING_AGENT", "CLOSED", "ADMIN", TERMINAL);
        conversation(6, false, 2, Answer.FAQ);
        terminal(6, "AI_ACTIVE", "CLOSED", "SYSTEM", TERMINAL);
        // 분모에만: 상담원 메시지가 있는 확인, 마지막 메시지가 공개 답변이 아닌 확인, 비회원 대화의 배송 답변
        conversation(7, false, 3, Answer.FAQ);
        agentMessage(7, 2, TERMINAL.minusSeconds(20));
        terminal(7, "AI_ACTIVE", "RESOLVED", "CUSTOMER", TERMINAL);
        conversation(8, false, 2, Answer.INTERNAL);
        terminal(8, "AI_ACTIVE", "RESOLVED", "CUSTOMER", TERMINAL);
        conversation(9, true, 2, Answer.SHIPMENT);
        terminal(9, "AI_ACTIVE", "RESOLVED", "GUEST", TERMINAL);
        // 확인 뒤에 순번이 더 나갔으면 확인한 답변을 특정할 수 없어 분자에서 뺀다
        conversation(10, false, 2, Answer.FAQ);
        jdbc.update("update support.support_conversation set last_seq = 3 where id = 10");
        terminal(10, "AI_ACTIVE", "RESOLVED", "CUSTOMER", TERMINAL);

        // 세지 않음: 열린 채 무응답인 대화
        conversation(11, false, 2, Answer.FAQ);
        jdbc.update("update support.support_conversation set status = 'AI_ACTIVE', open_member_id = member_id where id = 11");

        var counts = read(AS_OF);

        assertThat(counts).isEqualTo(new ConversationAutomaticResolutionCounts(12, 5));
        assertThat(counts.rate()).isEqualTo(new BigDecimal("0.4167"));
    }

    @Test
    void abandonedConversationsNeverBecomeResolutions() {
        conversation(1, false, 2, Answer.FAQ);
        terminal(1, "AI_ACTIVE", "CLOSED", "SYSTEM", TERMINAL);
        conversation(2, true, 2, Answer.FAQ);
        terminal(2, "WAITING_AGENT", "CLOSED", "ADMIN", TERMINAL);
        conversation(3, false, 2, Answer.FAQ);
        terminal(3, "AI_ACTIVE", "RESOLVED", "SYSTEM", TERMINAL);

        var counts = read(AS_OF);

        assertThat(counts).isEqualTo(new ConversationAutomaticResolutionCounts(3, 0));
        assertThat(counts.rate()).isEqualTo(new BigDecimal("0.0000"));
    }

    @Test
    void attributesTheFirstTerminalToTheSeoulDay() {
        confirmed(1, DAY_START.minus(1, ChronoUnit.MICROS));
        confirmed(2, DAY_START);
        confirmed(3, DAY_END.minus(1, ChronoUnit.MICROS));
        confirmed(4, DAY_END);

        assertThat(read(AS_OF)).isEqualTo(new ConversationAutomaticResolutionCounts(2, 2));
        assertThat(observation.read(DAY_END, DAY_END.plus(1, ChronoUnit.DAYS), AS_OF.plus(1, ChronoUnit.DAYS), 1))
            .isEqualTo(new ConversationAutomaticResolutionCounts(1, 1));
    }

    @Test
    void countsATerminalOnceItsWindowEndsExactlyAtTheCutoff() {
        confirmed(1, TERMINAL);
        confirmed(2, TERMINAL.plus(1, ChronoUnit.MICROS));
        Instant windowEnd = TERMINAL.plus(Duration.ofDays(1));

        assertThat(read(windowEnd.minusNanos(1))).isEqualTo(new ConversationAutomaticResolutionCounts(0, 0));
        assertThat(read(windowEnd)).isEqualTo(new ConversationAutomaticResolutionCounts(1, 1));
        assertThat(read(windowEnd.plus(1, ChronoUnit.MICROS))).isEqualTo(new ConversationAutomaticResolutionCounts(2, 2));
        assertThat(read(DAY_START.plusSeconds(60))).isEqualTo(new ConversationAutomaticResolutionCounts(0, 0));
    }

    @Test
    void rejectsInvalidWindows() {
        assertInvalid(null, DAY_END, 1);
        assertInvalid(DAY_END, DAY_START, 1);
        assertInvalid(DAY_START, DAY_START.plus(32, ChronoUnit.DAYS), 1);
        assertInvalid(DAY_START, DAY_END, 0);
    }

    private ConversationAutomaticResolutionCounts read(Instant asOf) {
        return observation.read(DAY_START, DAY_END, asOf, 1);
    }

    private void assertInvalid(Instant from, Instant to, int days) {
        assertThatExceptionOfType(ConversationMetricsException.class).isThrownBy(() -> observation.read(from, to, AS_OF, days))
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_WINDOW));
    }

    private void confirmed(long id, Instant terminalAt) {
        conversation(id, false, 2, Answer.FAQ);
        terminal(id, "AI_ACTIVE", "RESOLVED", "CUSTOMER", terminalAt);
    }

    private enum Answer { INTERNAL, FAQ, SHIPMENT, CATALOG }

    /** 첫 순번은 고객 질문, {@code lastSeq} 는 AI 답변인 끝난 대화. 소유자 아이디는 대화 아이디와 같다. */
    private void conversation(long id, boolean guest, long lastSeq, Answer answer) {
        Long memberId = guest ? null : id;
        Long guestId = guest ? id : null;
        Timestamp askedAt = Timestamp.from(DAY_START.minusSeconds(60));
        jdbc.update("""
            insert into support.support_conversation
                (id, created_at, updated_at, channel, last_seq, locale, member_id, guest_session_id, status, version)
            values (?, ?, ?, 'WEB', ?, 'KO', ?, ?, 'RESOLVED', 0)
            """, id, askedAt, askedAt, lastSeq, memberId, guestId);
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, author_guest_session_id, client_message_id, status, content,
                 created_at, updated_at)
            values (?, ?, 1, 'CUSTOMER', ?, ?, ?, 'COMPLETED', 'fixture', ?, ?)
            """, id * 100 + 1, id, memberId, guestId, new UUID(id, 1).toString(), askedAt, askedAt);
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, source_customer_message_id, knowledge_document_id, knowledge_revision_number,
                 shipment_answer, catalog_source_id, catalog_evidence_hash, status, content, created_at, updated_at)
            values (?, ?, ?, 'AI', ?, ?, ?, ?, ?, ?, 'COMPLETED', 'fixture', ?, ?)
            """, id * 100 + lastSeq, id, lastSeq, id * 100 + 1, answer == Answer.FAQ ? 10L : null, answer == Answer.FAQ ? 1 : null,
            answer == Answer.SHIPMENT, answer == Answer.CATALOG ? "public-product:" + id : null, answer == Answer.CATALOG ? "ab".repeat(32) : null,
            askedAt, askedAt);
    }

    private void agentMessage(long id, long seq, Instant createdAt) {
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, client_message_id, status, content, created_at, updated_at)
            values (?, ?, ?, 'AGENT', 99, ?, 'COMPLETED', 'fixture', ?, ?)
            """, id * 100 + seq, id, seq, new UUID(id, seq).toString(), Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private void terminal(long id, String from, String to, String actor, Instant occurredAt) {
        event(id, id, from, to, actor, occurredAt);
    }

    private void event(long eventId, long id, String from, String to, String actor, Instant occurredAt) {
        Timestamp at = Timestamp.from(occurredAt);
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type, actor_member_id, occurred_at, created_at, updated_at)
            values (?, ?, 'STATUS_CHANGED', ?, ?, ?, ?, ?, ?, ?)
            """, eventId, id, from, to, actor, "GUEST".equals(actor) || "SYSTEM".equals(actor) ? null : id, at, at, at);
    }
}
