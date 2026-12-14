package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import java.time.Instant;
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

    protected CsMessageFeedbackQueryResult insert(CsMessageFeedback value) {
        return tx.execute(status -> feedback.insertAndFlush(value));
    }

    protected long count() {
        return jdbc.queryForObject("select count(*) from support.support_cs_message_feedback", Long.class);
    }
}
