package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.CsMessageFeedbackAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.mapper.MessageMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.port.in.CsMessageFeedbackAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.CsMessageFeedbackAdminFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackAdminProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 운영자 AI 답변 피드백 어드민 흐름(#472) — 등록 → 개선 목록(AI 메시지 본문 벌크 조회) → 사유별 집계를 실제 저장소로 잇는다. H2 · PostgreSQL 에서 같이 본다.
 * 메시지 행은 원시 SQL 로 넣는다(대화 행 없이도 귀속 판정은 메시지의 대화 아이디 · 작성자 유형만 본다). 본문 · 메모는 합성 값이다.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({SupportServiceFeaturesConfig.class, CsMessageFeedbackRepositoryAdapter.class, MessageRepositoryAdapter.class, MessageMapperImpl.class,
    CsMessageFeedbackProcessor.class, CsMessageFeedbackAdminProcessor.class, CsMessageFeedbackAdminFacade.class, CsMessageFeedbackAdminPresenter.class,
    SupportAdminAuditProcessor.class, CsMessageFeedbackAdminFlowPersistenceContract.Config.class})
abstract class CsMessageFeedbackAdminFlowPersistenceContract {

    private static final long CONVERSATION = 7_001L;
    private static final long OTHER_CONVERSATION = 7_002L;
    private static final long AI_MESSAGE = 8_002L;
    private static final long SECOND_AI_MESSAGE = 8_004L;
    private static final long CUSTOMER_MESSAGE = 8_001L;
    private static final long REVIEWER = 41L;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Autowired CsMessageFeedbackAdminUseCase useCase;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactionManager;
    private JdbcTemplate jdbc;

    @TestConfiguration
    static class Config {
        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(1, 1);
        }
    }

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("delete from support.support_cs_message_feedback");
        jdbc.update("delete from support.support_message where conversation_id in (?, ?)", CONVERSATION, OTHER_CONVERSATION);
        customerMessage(CUSTOMER_MESSAGE, CONVERSATION, 1);
        aiMessage(AI_MESSAGE, CONVERSATION, 2, CUSTOMER_MESSAGE, "환불은 수령 후 7일 안에 [PHONE] 로 문의해 주세요.");
        customerMessage(CUSTOMER_MESSAGE + 2, CONVERSATION, 3);
        aiMessage(SECOND_AI_MESSAGE, CONVERSATION, 4, CUSTOMER_MESSAGE + 2, "교환은 지원하지 않습니다.");
        customerMessage(9_001L, OTHER_CONVERSATION, 1);
        aiMessage(9_002L, OTHER_CONVERSATION, 2, 9_001L, "다른 대화의 답변");
    }

    @Test
    void registerListAndSummarizeWithStoredContentsInOneBulkRead() {
        var created = useCase.create(CONVERSATION, AI_MESSAGE, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, " 기간 안내 오류 · 문의 synthetic@example.com ");
        assertThat(created.created()).isTrue();
        assertThat(created.memo()).isEqualTo("기간 안내 오류 · 문의 [EMAIL]");

        var replayed = useCase.create(CONVERSATION, AI_MESSAGE, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, "기간 안내 오류 · 문의 other@example.com");
        assertThat(replayed.created()).isFalse();
        assertThat(replayed.feedbackId()).isEqualTo(created.feedbackId());
        assertThat(replayed.createdAt()).isEqualTo(created.createdAt());

        assertThatThrownBy(() -> useCase.create(CONVERSATION, AI_MESSAGE, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE, null))
            .isInstanceOfSatisfying(ConversationException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT));
        useCase.create(CONVERSATION, AI_MESSAGE, REVIEWER + 1, CsMessageFeedbackReason.NO_EVIDENCE, null);
        useCase.create(CONVERSATION, SECOND_AI_MESSAGE, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, "   ");

        LocalDate today = LocalDate.now(SEOUL);
        var first = useCase.readImprovements(today.minusDays(1), today.plusDays(1), 2, null);
        assertThat(first.items()).hasSize(2);
        assertThat(first.nextCursor()).isNotNull();
        var second = useCase.readImprovements(today.minusDays(1), today.plusDays(1), 2, first.nextCursor());
        assertThat(second.items()).hasSize(1);
        assertThat(second.nextCursor()).isNull();

        var all = new java.util.ArrayList<>(first.items());
        all.addAll(second.items());
        assertThat(all).extracting(item -> item.messageId() + ":" + item.messageContent()).containsExactlyInAnyOrder(
            AI_MESSAGE + ":환불은 수령 후 7일 안에 [PHONE] 로 문의해 주세요.",
            AI_MESSAGE + ":환불은 수령 후 7일 안에 [PHONE] 로 문의해 주세요.",
            SECOND_AI_MESSAGE + ":교환은 지원하지 않습니다.");
        assertThat(all).filteredOn(item -> item.messageId().equals(String.valueOf(SECOND_AI_MESSAGE))).singleElement()
            .satisfies(item -> assertThat(item.memo()).isNull());

        var summary = useCase.readReasonSummary(today.minusDays(1), today.plusDays(1));
        assertThat(summary.reasons()).extracting(count -> count.reason().code()).containsExactly("WRONG_ANSWER", "NO_EVIDENCE", "POLICY_VIOLATION");
        assertThat(summary.reasons()).extracting(count -> count.flaggedMessageCount()).containsExactly(2L, 1L, 0L);
        assertThat(summary.reasons()).extracting(count -> count.feedbackCount()).containsExactly(2L, 1L, 0L);
        assertThat(summary.flaggedMessageCount()).isEqualTo(2);
        assertThat(summary.feedbackCount()).isEqualTo(3);
    }

    @Test
    void onlyAnAiMessageOfThatConversationCanReceiveFeedback() {
        for (long[] target : new long[][] {{CONVERSATION, CUSTOMER_MESSAGE}, {CONVERSATION, 9_002L}, {OTHER_CONVERSATION, AI_MESSAGE}, {CONVERSATION, 1L}}) {
            assertThatThrownBy(() -> useCase.create(target[0], target[1], REVIEWER, CsMessageFeedbackReason.POLICY_VIOLATION, null))
                .isInstanceOfSatisfying(ConversationException.class,
                    error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.CS_MESSAGE_FEEDBACK_TARGET_NOT_FOUND));
        }
        assertThat(jdbc.queryForObject("select count(*) from support.support_cs_message_feedback", Long.class)).isZero();
    }

    @Test
    void aFeedbackRowPointingAtACustomerMessageNeverExposesItsContent() {
        // 등록 API 는 막지만 직접 적재 · 이관 행이 고객 메시지를 가리킬 수 있다 — 목록의 마지막 방어선은 실제 저장소의 작성자(AI) 조건이다
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbc.update("""
            insert into support.support_cs_message_feedback
              (id, created_at, updated_at, conversation_id, masked_memo, message_id, reason, reviewer_member_id)
            values (?, ?, ?, ?, null, ?, 'WRONG_ANSWER', ?)
            """, 6_001L, now, now, CONVERSATION, CUSTOMER_MESSAGE, REVIEWER);

        LocalDate today = LocalDate.now(SEOUL);
        var page = useCase.readImprovements(today.minusDays(1), today.plusDays(1), 10, null);

        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.messageId()).isEqualTo(String.valueOf(CUSTOMER_MESSAGE));
            assertThat(item.messageContent()).isNull();
        });
    }

    @Test
    void registrationRefusesToJoinAnOuterTransaction() {
        // 유일 위반 뒤 재판정은 롤백이 끝난 새 트랜잭션이어야 한다 — 바깥 트랜잭션에 합류하면 rollback-only 안에서 다시 읽게 된다
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            useCase.create(CONVERSATION, AI_MESSAGE, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, null)))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(jdbc.queryForObject("select count(*) from support.support_cs_message_feedback", Long.class)).isZero();
    }

    private void customerMessage(long id, long conversationId, long seq) {
        insertMessage(id, conversationId, seq, "CUSTOMER", 5L, java.util.UUID.nameUUIDFromBytes(Long.toString(id).getBytes()).toString(), null,
            "합성 고객 문의");
    }

    private void aiMessage(long id, long conversationId, long seq, long sourceCustomerMessageId, String content) {
        insertMessage(id, conversationId, seq, "AI", null, null, sourceCustomerMessageId, content);
    }

    private void insertMessage(long id, long conversationId, long seq, String authorType, Long authorMemberId, String clientMessageId, Long source,
                               String content) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbc.update("""
            insert into support.support_message
              (id, created_at, updated_at, author_member_id, author_type, client_message_id, content, conversation_id, seq, shipment_answer,
               source_customer_message_id, status)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, false, ?, 'COMPLETED')
            """, id, now, now, authorMemberId, authorType, clientMessageId, content, conversationId, seq, source);
    }
}
