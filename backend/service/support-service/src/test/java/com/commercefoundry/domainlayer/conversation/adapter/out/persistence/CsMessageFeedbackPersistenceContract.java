package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonSummaryQuery;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import java.time.Instant;
import java.time.ZoneOffset;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 상담 AI 메시지 운영자 피드백(#472) 저장 경계 — 삽입 · 재조회 · 작성 시각 왕복을 H2 · PostgreSQL 에서 같이 본다.
 * 유일 위반의 도메인 오류 변환 · 동시 삽입 · DB check 는 서버 오류 필드가 있는 PostgreSQL 쪽({@link CsMessageFeedbackPostgresPersistenceTest})에서 본다.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({SupportServiceFeaturesConfig.class, CsMessageFeedbackRepositoryAdapter.class})
abstract class CsMessageFeedbackPersistenceContract {

    protected static final long CONVERSATION = 21L;
    protected static final long MESSAGE = 31L;
    protected static final long REVIEWER = 41L;

    @Autowired CsMessageFeedbackRepositoryPort feedback;
    @Autowired PlatformTransactionManager manager;
    @Autowired DataSource dataSource;
    protected TransactionTemplate tx;
    protected JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        tx = new TransactionTemplate(manager);
        jdbc = new JdbcTemplate(dataSource);
        // @Immutable 엔티티라 JPQL 일괄 삭제 대신 테이블을 직접 비운다
        jdbc.update("delete from support.support_cs_message_feedback");
    }

    @Test
    void insertReturnsTheStoredReceiptThatALaterReadRestoresExactly() {
        var original = new CsMessageFeedback(11, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, "합성 마스킹 메모");

        var receipt = insert(original);

        assertThat(receipt.feedback()).isEqualTo(original);
        assertThat(receipt.feedback().maskedMemo()).isEqualTo("합성 마스킹 메모");
        assertThat(receipt.createdAt()).isNotNull();
        // DB 칸은 마이크로초다 — 메모리의 나노초 시각이 아니라 저장된 값을 돌려줘야 재조회 영수증과 같다
        assertThat(receipt.createdAt().getNano() % 1_000).isZero();
        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER)).contains(receipt);
    }

    @Test
    void anotherReviewerOrAnotherMessageIsAStandaloneRow() {
        var first = insert(new CsMessageFeedback(11, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, null));
        var otherReviewer = insert(new CsMessageFeedback(12, CONVERSATION, MESSAGE, REVIEWER + 1, CsMessageFeedbackReason.POLICY_VIOLATION, null));
        var otherMessage = insert(new CsMessageFeedback(13, CONVERSATION, MESSAGE + 1, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, null));

        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER)).contains(first);
        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER + 1)).contains(otherReviewer);
        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE + 1, REVIEWER)).contains(otherMessage);
        assertThat(count()).isEqualTo(3);
    }

    @Test
    void lookupFollowsTheUniqueKeyAndLeavesTheConversationComparisonToTheCaller() {
        var stored = insert(new CsMessageFeedback(14, CONVERSATION + 1, MESSAGE, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, null));

        // 대화 아이디는 조회 조건이 아니다 — 다른 대화로 요청한 호출자도 이 행을 받고, 대화 불일치 판정은 호출자가 한다
        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER)).contains(stored);
        assertThat(stored.feedback().conversationId()).isNotEqualTo(CONVERSATION);
    }

    @Test
    void insertOutsideACallerTransactionIsRefusedBeforeTouchingTheTable() {
        var value = new CsMessageFeedback(15, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, null);

        // MANDATORY — flush · detach · 재조회를 호출자의 한 트랜잭션에 묶는 계약이라, 트랜잭션 없이 부르면 쓰기 전에 실패한다
        assertThatThrownBy(() -> feedback.insertAndFlush(value)).isInstanceOf(IllegalTransactionStateException.class);
        assertThat(count()).isZero();
    }

    @Test
    void everyReasonIsAcceptedByTheDatabaseAndRestored() {
        long id = 100;
        for (CsMessageFeedbackReason reason : CsMessageFeedbackReason.values()) {
            id++;
            var stored = insert(new CsMessageFeedback(id, CONVERSATION, id, REVIEWER, reason, null));
            assertThat(feedback.findByMessageIdAndReviewerMemberId(id, REVIEWER).orElseThrow().feedback().reason()).isEqualTo(reason);
            assertThat(stored.feedback().maskedMemo()).isNull();
        }
        assertThat(count()).isEqualTo(CsMessageFeedbackReason.values().length);
    }

    @Test
    void improvementReadReturnsTheStoredReceiptAndStopsWhenThePageIsExactlyFull() {
        var stored = insert(new CsMessageFeedback(16, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, "합성 [EMAIL] 메모"));
        Instant from = stored.createdAt();
        Instant to = from.plusNanos(1_000);

        var page = feedback.findForImprovement(new CsMessageFeedbackImprovementQuery(from, to, 1, null));
        assertThat(page.items()).containsExactly(stored);
        assertThat(page.nextCursor()).isNull();
        assertThat(feedback.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER)).contains(stored);

        var empty = feedback.findForImprovement(new CsMessageFeedbackImprovementQuery(from, to, 1, new Cursor(from, stored.feedback().id())));
        assertThat(empty.items()).isEmpty();
        assertThat(empty.nextCursor()).isNull();
    }

    @Test
    void improvementQueryRequiresBothOrderedBoundsAndABoundedPageSize() {
        Instant from = Instant.EPOCH;
        Instant to = from.plusSeconds(1);

        assertThatThrownBy(() -> new CsMessageFeedbackImprovementQuery(null, to, 1, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackImprovementQuery(from, null, 1, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackImprovementQuery(from, from, 1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackImprovementQuery(to, from, 1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackImprovementQuery(from, to, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackImprovementQuery(from, to, 101, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new CsMessageFeedbackImprovementQuery(from, to, 100, null).size()).isEqualTo(100);
    }

    @Test
    void improvementCursorRequiresAPositiveIdAndAStoredTimestampWithinThePeriod() {
        Instant from = Instant.EPOCH;
        Instant to = from.plusSeconds(1);

        assertThatThrownBy(() -> new Cursor(null, 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Cursor(from, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Cursor(from.plusNanos(1), 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackImprovementQuery(from, to, 1, new Cursor(from.minusNanos(1_000), 1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackImprovementQuery(from, to, 1, new Cursor(to, 1)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reasonCountsIncludeTheStartExcludeTheEndAndKeepSubMicrosecondBoundariesExact() {
        Instant base = Instant.parse("2026-01-05T09:00:00.999999Z");
        storeAt(201, MESSAGE + 1, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, base.minusNanos(1_000));
        storeAt(202, MESSAGE + 2, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, base);
        storeAt(203, MESSAGE + 3, REVIEWER, CsMessageFeedbackReason.POLICY_VIOLATION, base.plusNanos(1_000));
        storeAt(204, MESSAGE + 4, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, base.plusNanos(2_000));

        var period = new CsMessageFeedbackReasonSummaryQuery(base, base.plusNanos(2_000));
        assertThat(feedback.countByReason(period)).containsExactlyInAnyOrder(
            new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.WRONG_ANSWER, 1, 1),
            new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.POLICY_VIOLATION, 1, 1));
        assertThat(feedback.countAll(period)).isEqualTo(new CsMessageFeedbackCountQueryResult(2, 2));

        // 저장 칸이 마이크로초라 두 경계를 올림한다 — (base, base+1.1µs) 는 [base+1µs, base+2µs) 와 같다
        var subMicro = new CsMessageFeedbackReasonSummaryQuery(base.plusNanos(100), base.plusNanos(1_100));
        assertThat(feedback.countByReason(subMicro))
            .containsExactly(new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.POLICY_VIOLATION, 1, 1));
        assertThat(feedback.countAll(subMicro)).isEqualTo(new CsMessageFeedbackCountQueryResult(1, 1));
    }

    @Test
    void reasonCountsSeparateReviewerMarksFromDistinctMessages() {
        Instant at = Instant.parse("2026-02-10T01:00:00.000001Z");
        // 같은 메시지를 두 운영자가 같은 사유로 표시 — 행 2, 메시지 1
        storeAt(301, MESSAGE, REVIEWER, CsMessageFeedbackReason.POLICY_VIOLATION, at);
        storeAt(302, MESSAGE, REVIEWER + 1, CsMessageFeedbackReason.POLICY_VIOLATION, at);
        // 같은 메시지를 세 번째 운영자는 다른 사유로 표시 — 전체 서로 다른 메시지 수는 사유별 합보다 작다
        storeAt(303, MESSAGE, REVIEWER + 2, CsMessageFeedbackReason.WRONG_ANSWER, at.plusSeconds(1));
        storeAt(304, MESSAGE + 1, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, at.plusSeconds(2));

        var period = new CsMessageFeedbackReasonSummaryQuery(at, at.plusSeconds(3));
        var byReason = feedback.countByReason(period);
        assertThat(byReason).containsExactlyInAnyOrder(
            new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.POLICY_VIOLATION, 2, 1),
            new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.WRONG_ANSWER, 2, 2));
        var total = feedback.countAll(period);
        assertThat(total).isEqualTo(new CsMessageFeedbackCountQueryResult(4, 2));
        assertThat(total.flaggedMessageCount()).isLessThan(byReason.stream().mapToLong(CsMessageFeedbackReasonCountQueryResult::flaggedMessageCount).sum());
    }

    @Test
    void reasonCountsOfAnEmptyPeriodAreZero() {
        Instant at = Instant.parse("2026-03-01T00:00:00Z");
        storeAt(401, MESSAGE, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, at);

        var empty = new CsMessageFeedbackReasonSummaryQuery(at.plusSeconds(1), at.plusSeconds(2));
        assertThat(feedback.countByReason(empty)).isEmpty();
        assertThat(feedback.countAll(empty)).isEqualTo(new CsMessageFeedbackCountQueryResult(0, 0));
        // 올림하면 같은 마이크로초가 되는 기간도 빈 기간이다
        var collapsed = new CsMessageFeedbackReasonSummaryQuery(at.plusNanos(100), at.plusNanos(200));
        assertThat(feedback.countByReason(collapsed)).isEmpty();
        assertThat(feedback.countAll(collapsed)).isEqualTo(new CsMessageFeedbackCountQueryResult(0, 0));
    }

    @Test
    void reasonSummaryQueryRequiresBothOrderedBounds() {
        Instant from = Instant.EPOCH;
        Instant to = from.plusSeconds(1);

        assertThatThrownBy(() -> new CsMessageFeedbackReasonSummaryQuery(null, to)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackReasonSummaryQuery(from, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackReasonSummaryQuery(from, from)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsMessageFeedbackReasonSummaryQuery(to, from)).isInstanceOf(IllegalArgumentException.class);
    }

    /** 작성 시각을 정해 넣는다 — 감사 리스너가 현재 시각을 채우는 어댑터 삽입 대신 테이블에 직접 쓴다. */
    protected void storeAt(long id, long messageId, long reviewerMemberId, CsMessageFeedbackReason reason, Instant createdAt) {
        var at = createdAt.atOffset(ZoneOffset.UTC);
        jdbc.update("""
            insert into support.support_cs_message_feedback
              (id, created_at, updated_at, conversation_id, masked_memo, message_id, reason, reviewer_member_id)
            values (?, ?, ?, ?, ?, ?, ?, ?)
            """, id, at, at, CONVERSATION, null, messageId, reason.name(), reviewerMemberId);
    }

    protected CsMessageFeedbackQueryResult insert(CsMessageFeedback value) {
        return tx.execute(status -> feedback.insertAndFlush(value));
    }

    protected long count() {
        return jdbc.queryForObject("select count(*) from support.support_cs_message_feedback", Long.class);
    }
}
