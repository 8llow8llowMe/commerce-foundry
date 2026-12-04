package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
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

    private void rawInsert(long id, long messageId, String reason, String memo) {
        jdbc.update("""
            insert into support.support_cs_message_feedback
              (id, created_at, updated_at, conversation_id, masked_memo, message_id, reason, reviewer_member_id)
            values (?, current_timestamp, current_timestamp, ?, ?, ?, ?, ?)
            """, id, CONVERSATION, memo, messageId, reason, REVIEWER);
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
