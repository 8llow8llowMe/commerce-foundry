package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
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
    "spring.datasource.type=com.zaxxer.hikari.HikariDataSource",
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
class CsMessageFeedbackPostgresPersistenceTest extends CsMessageFeedbackPersistenceContract {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Test
    void secondWriteForTheSameMessageAndReviewerBecomesAFeedbackConflictAndKeepsTheOriginal() {
        var original = insert(new CsMessageFeedback(11, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, "합성 메모"));

        assertThatThrownBy(() -> insert(new CsMessageFeedback(12, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, null)))
            .isInstanceOfSatisfying(ConversationException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT);
                assertThat(error.getErrorCode().getCode()).isEqualTo("SUPPORT_031");
                assertThat(error.getCause()).isNull();
            });

        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER)).contains(original);
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void otherIntegrityViolationsAreNotTranslated() {
        insert(new CsMessageFeedback(11, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, null));

        // 같은 아이디(PK 위반)는 유일 키 충돌이 아니다 — 그대로 올린다
        assertThatThrownBy(() -> insert(new CsMessageFeedback(11, CONVERSATION, MESSAGE + 1, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, null)))
            .isInstanceOf(DataIntegrityViolationException.class)
            .isNotInstanceOf(ConversationException.class);
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void concurrentWritesForTheSameReviewerLeaveExactlyOneRow() throws Exception {
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<CsMessageFeedbackQueryResult> holder = executor.submit(() -> tx.execute(status -> {
                var receipt = feedback.insertAndFlush(new CsMessageFeedback(71, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, null));
                inserted.countDown();
                await(release);
                return receipt;
            }));
            Future<Throwable> contender;
            try {
                ready(inserted, holder);
                contender = executor.submit(() -> catchThrowable(
                    () -> insert(new CsMessageFeedback(72, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.POLICY_VIOLATION, null))));
                // 두 번째 쓰기가 유일 인덱스에서 첫 트랜잭션을 기다리는 것을 확인한 뒤 첫 쓰기를 커밋한다
                awaitLockWaiter(contender);
            } finally {
                release.countDown();
            }

            assertThat(holder.get(10, TimeUnit.SECONDS).feedback().id()).isEqualTo(71);
            assertThat(contender.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(ConversationException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT));
        }
        assertThat(count()).isEqualTo(1);
        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER).orElseThrow().feedback().id()).isEqualTo(71);
    }

    @Test
    void databaseRejectsUnknownReasonAndInvalidRows() {
        assertThatThrownBy(() -> rawInsert(81, MESSAGE, "OTHER", null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("support_cs_message_feedback_reason_check");
        assertThatThrownBy(() -> rawInsert(82, MESSAGE, "NO_EVIDENCE", "   "))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_cs_message_feedback_state");
        assertThatThrownBy(() -> rawInsert(0, MESSAGE, "NO_EVIDENCE", null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_cs_message_feedback_state");
        assertThatThrownBy(() -> rawInsert(83, 0, "NO_EVIDENCE", null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_support_cs_message_feedback_state");
        assertThat(count()).isZero();
    }

    @Test
    void improvementPagesKeepThePeriodAndTraverseTiedTimestampsExactlyOnce() {
        Instant from = Instant.parse("2026-01-05T09:00:00.000010Z");
        Instant tied = from.plusNanos(123_000);
        Instant to = from.plusSeconds(1);
        String maskedMemo = "  합성 [EMAIL]\n[PHONE] 메모  ";

        insertAt(53, tied, null);
        insertAt(90, from.minusNanos(1_000), null);
        insertAt(55, tied, maskedMemo);
        insertAt(99, to, null);
        insertAt(51, from, null);
        insertAt(13, to.minusNanos(1_000), null);
        insertAt(54, tied, null);
        insertAt(100, to.plusNanos(1_000), null);

        var first = feedback.findForImprovement(new CsMessageFeedbackImprovementQuery(from, to, 2, null));
        assertThat(first.items()).extracting(result -> result.feedback().id()).containsExactly(13L, 55L);
        assertThat(first.nextCursor()).isEqualTo(new Cursor(tied, 55));
        var expected = new CsMessageFeedbackQueryResult(
            new CsMessageFeedback(55, CONVERSATION, MESSAGE + 55, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, maskedMemo), tied);
        assertThat(first.items().getLast()).isEqualTo(expected);
        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE + 55, REVIEWER)).contains(expected);

        var second = feedback.findForImprovement(new CsMessageFeedbackImprovementQuery(from, to, 2, first.nextCursor()));
        assertThat(second.items()).extracting(result -> result.feedback().id()).containsExactly(54L, 53L);
        assertThat(second.nextCursor()).isEqualTo(new Cursor(tied, 53));

        var third = feedback.findForImprovement(new CsMessageFeedbackImprovementQuery(from, to, 2, second.nextCursor()));
        assertThat(third.items()).extracting(result -> result.feedback().id()).containsExactly(51L);
        assertThat(third.items().getFirst().createdAt()).isEqualTo(from);
        assertThat(third.nextCursor()).isNull();

        var empty = feedback.findForImprovement(new CsMessageFeedbackImprovementQuery(to.plusSeconds(1), to.plusSeconds(2), 2, null));
        assertThat(empty.items()).isEmpty();
        assertThat(empty.nextCursor()).isNull();
        assertThat(count()).isEqualTo(8);
    }

    @Test
    void improvementReadKeepsSubMicrosecondBoundariesExact() {
        Instant base = Instant.parse("2026-01-05T09:00:00.999999Z");
        insertAt(61, base, null);
        insertAt(62, base.plusNanos(1_000), null);
        insertAt(63, base.plusNanos(2_000), null);

        var page = feedback.findForImprovement(new CsMessageFeedbackImprovementQuery(base.plusNanos(100), base.plusNanos(1_100), 2, null));
        assertThat(page.items()).extracting(result -> result.feedback().id()).containsExactly(62L);
        assertThat(page.nextCursor()).isNull();

        var empty = feedback.findForImprovement(new CsMessageFeedbackImprovementQuery(base.plusNanos(100), base.plusNanos(200), 2, null));
        assertThat(empty.items()).isEmpty();
        assertThat(empty.nextCursor()).isNull();
    }

    private void insertAt(long id, Instant createdAt, String memo) {
        rawInsert(id, MESSAGE + id, CsMessageFeedbackReason.NO_EVIDENCE.name(), memo, createdAt.atOffset(ZoneOffset.UTC));
    }

    private void rawInsert(long id, long messageId, String reason, String memo) {
        rawInsert(id, messageId, reason, memo, OffsetDateTime.now(ZoneOffset.UTC));
    }

    private void rawInsert(long id, long messageId, String reason, String memo, OffsetDateTime createdAt) {
        jdbc.update("""
            insert into support.support_cs_message_feedback
              (id, created_at, updated_at, conversation_id, masked_memo, message_id, reason, reviewer_member_id)
            values (?, ?, ?, ?, ?, ?, ?, ?)
            """, id, createdAt, createdAt, CONVERSATION, memo, messageId, reason, REVIEWER);
    }

    /**
     * 피드백 insert 가 다른 세션의 잠금을 기다리는지 pg_stat_activity 로 본다. 이 조회는 트랜잭션 밖(클래스가 NOT_SUPPORTED)이라 매번 새 스냅숏이다 —
     * 클래스에 @Transactional 을 붙이면 한 트랜잭션 안에서 pg_stat_activity 스냅숏이 고정돼 대기자가 끝내 보이지 않는다.
     */
    private void awaitLockWaiter(Future<Throwable> contender) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (contender.isDone()) {
                Throwable outcome = contender.get();
                throw new AssertionError("Second writer finished without waiting on the unique index: " + outcome, outcome);
            }
            Long waiting = jdbc.queryForObject("""
                select count(*) from pg_stat_activity
                where datname = current_database() and wait_event_type = 'Lock' and pid <> pg_backend_pid()
                  and query ilike 'insert into support.support_cs_message_feedback%'
                """, Long.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Second writer never waited on the unique index");
    }

    private static void await(CountDownLatch signal) {
        try {
            if (!signal.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for transaction coordination");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted transaction coordination", failure);
        }
    }

    private static void ready(CountDownLatch signal, Future<?> worker) throws Exception {
        if (!signal.await(10, TimeUnit.SECONDS)) {
            worker.get(1, TimeUnit.SECONDS);
            throw new AssertionError("Worker completed without reaching coordination point");
        }
    }
}
