package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.adminaudit.application.model.SupportAdminAuditAction;
import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller.CsMessageFeedbackAdminController;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.CsMessageFeedbackAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort.Page;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.MessageQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonSummaryQuery;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackAdminProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.audit.AdminAudited;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

/** 운영자 AI 답변 피드백 어드민 유스케이스(#472) — 판정 순서 · 멱등 · 경합 재판정 · 메모 마스킹 · 기간 · 커서 · 장애 번역 · 감사. 테스트 값은 모두 합성이다. */
class CsMessageFeedbackAdminFacadeTest {

    private static final long CONVERSATION = 101L;
    private static final long MESSAGE = 201L;
    private static final long REVIEWER = 99L;
    private static final Instant STORED_AT = Instant.parse("2026-12-01T03:00:00.000001Z");
    private static final LocalDate FROM = LocalDate.parse("2026-12-01");
    private static final LocalDate TO = LocalDate.parse("2026-12-02");
    private static final Instant FROM_UTC = Instant.parse("2026-11-30T15:00:00Z");
    private static final Instant TO_UTC = Instant.parse("2026-12-01T15:00:00Z");

    private final CsMessageFeedbackRepositoryPort feedbackPort = mock(CsMessageFeedbackRepositoryPort.class);
    private final MessageRepositoryPort messagePort = mock(MessageRepositoryPort.class);
    private final ConversationRepositoryPort conversationPort = mock(ConversationRepositoryPort.class);
    private final SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
    private final CsMessageFeedbackProcessor reads = new CsMessageFeedbackProcessor(feedbackPort);
    private final CsMessageFeedbackAdminFacade facade = new CsMessageFeedbackAdminFacade(new CsMessageFeedbackAdminProcessor(reads, feedbackPort, messagePort,
        conversationPort, ids), reads, new CsMessageFeedbackAdminPresenter(), new SupportAdminAuditProcessor());
    private final Logger logger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
    private ListAppender<ILoggingEvent> audit;

    @BeforeEach
    void attach() {
        audit = new ListAppender<>();
        audit.start();
        logger.addAppender(audit);
        when(ids.generateId()).thenReturn(301L);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(audit);
    }

    @Test
    void attributionIsJudgedBeforeTheMemoPolicyAndTheStore() {
        when(messagePort.existsByIdAndConversationIdAndAuthorType(MESSAGE, CONVERSATION, MessageAuthorType.AI)).thenReturn(false);

        assertCode(() -> create(CsMessageFeedbackReason.WRONG_ANSWER, "x".repeat(1_001)), ConversationErrorCode.CS_MESSAGE_FEEDBACK_TARGET_NOT_FOUND);

        verifyNoInteractions(feedbackPort, ids);
        assertAudit("FAILURE");
    }

    @Test
    void memoPolicyIsJudgedBeforeTheIdempotencyLookup() {
        aiMessageExists();

        assertCode(() -> create(CsMessageFeedbackReason.WRONG_ANSWER, "x".repeat(501)), ConversationErrorCode.INVALID_FEEDBACK_MEMO);
        assertCode(() -> create(CsMessageFeedbackReason.WRONG_ANSWER, "x".repeat(1_001)), ConversationErrorCode.INVALID_FEEDBACK_MEMO);
        assertCode(() -> create(CsMessageFeedbackReason.WRONG_ANSWER, "합성\u0000메모"), ConversationErrorCode.INVALID_FEEDBACK_MEMO);

        verifyNoInteractions(feedbackPort, ids);
    }

    @Test
    void newFeedbackStoresTheMaskedMemoUnderTheTokenReviewer() {
        aiMessageExists();
        when(feedbackPort.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER)).thenReturn(Optional.empty());
        when(feedbackPort.insertAndFlush(any())).thenAnswer(call -> new CsMessageFeedbackQueryResult(call.getArgument(0), STORED_AT));

        var created = create(CsMessageFeedbackReason.NO_EVIDENCE, "  고객 010-1234-5678 · synthetic.user@example.com 로 재안내 필요  ");

        var stored = ArgumentCaptor.forClass(CsMessageFeedback.class);
        verify(feedbackPort).insertAndFlush(stored.capture());
        assertThat(stored.getValue()).isEqualTo(new CsMessageFeedback(301L, CONVERSATION, MESSAGE, REVIEWER, CsMessageFeedbackReason.NO_EVIDENCE,
            "고객 [PHONE] · [EMAIL] 로 재안내 필요"));
        assertThat(created.created()).isTrue();
        assertThat(created.feedbackId()).isEqualTo("301");
        assertThat(created.conversationId()).isEqualTo("101");
        assertThat(created.messageId()).isEqualTo("201");
        assertThat(created.reason().code()).isEqualTo("NO_EVIDENCE");
        assertThat(created.memo()).isEqualTo("고객 [PHONE] · [EMAIL] 로 재안내 필요").doesNotContain("010-1234-5678", "example.com");
        assertThat(created.createdAt()).isEqualTo(STORED_AT);
        assertAudit("SUCCESS");
        assertThat(audit.list.getFirst().getFormattedMessage()).doesNotContain("NO_EVIDENCE", "재안내", "[PHONE]");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "\n\t "})
    void blankMemoIsStoredAsNoMemo(String memo) {
        aiMessageExists();
        when(feedbackPort.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER)).thenReturn(Optional.empty());
        when(feedbackPort.insertAndFlush(any())).thenAnswer(call -> new CsMessageFeedbackQueryResult(call.getArgument(0), STORED_AT));

        assertThat(create(CsMessageFeedbackReason.POLICY_VIOLATION, memo).memo()).isNull();

        var stored = ArgumentCaptor.forClass(CsMessageFeedback.class);
        verify(feedbackPort).insertAndFlush(stored.capture());
        assertThat(stored.getValue().maskedMemo()).isNull();
    }

    @Test
    void sameReviewerSameReasonAndMaskedMemoReplaysTheExistingRow() {
        aiMessageExists();
        when(feedbackPort.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER))
            .thenReturn(Optional.of(existing(CsMessageFeedbackReason.WRONG_ANSWER, "연락처 [PHONE] 안내 누락")));

        // 원문이 달라도 마스킹 · 정리 뒤 값이 같으면 같은 피드백이다
        var replayed = create(CsMessageFeedbackReason.WRONG_ANSWER, " 연락처 010-9876-5432 안내 누락 ");

        assertThat(replayed.created()).isFalse();
        assertThat(replayed.feedbackId()).isEqualTo("777");
        assertThat(replayed.memo()).isEqualTo("연락처 [PHONE] 안내 누락");
        verify(feedbackPort, never()).insertAndFlush(any());
        verifyNoInteractions(ids);
        assertAudit("SUCCESS");
    }

    @ParameterizedTest
    @CsvSource(value = {"NO_EVIDENCE, 같은 메모", "WRONG_ANSWER, 다른 메모", "WRONG_ANSWER, NULL"}, nullValues = "NULL")
    void differentReasonOrMemoIsAConflict(CsMessageFeedbackReason reason, String memo) {
        aiMessageExists();
        when(feedbackPort.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER)).thenReturn(Optional.of(existing(CsMessageFeedbackReason.WRONG_ANSWER, "같은 메모")));

        assertCode(() -> create(reason, memo), ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT);

        verify(feedbackPort, never()).insertAndFlush(any());
        assertAudit("FAILURE");
    }

    @Test
    void insertRaceIsRejudgedInAFreshReadAndReplaysTheWinnerWhenItIsTheSame() {
        aiMessageExists();
        when(feedbackPort.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(existing(CsMessageFeedbackReason.WRONG_ANSWER, null)));
        when(feedbackPort.insertAndFlush(any())).thenThrow(new ConversationException(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT));

        var replayed = create(CsMessageFeedbackReason.WRONG_ANSWER, null);

        assertThat(replayed.created()).isFalse();
        assertThat(replayed.feedbackId()).isEqualTo("777");
        var order = inOrder(feedbackPort);
        order.verify(feedbackPort).findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER);
        order.verify(feedbackPort).insertAndFlush(any());
        order.verify(feedbackPort).findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER);
        assertAudit("SUCCESS");
    }

    @Test
    void insertRaceAgainstADifferentWinnerIsAConflict() {
        aiMessageExists();
        when(feedbackPort.findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(existing(CsMessageFeedbackReason.POLICY_VIOLATION, null)));
        when(feedbackPort.insertAndFlush(any())).thenThrow(new ConversationException(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT));

        assertCode(() -> create(CsMessageFeedbackReason.WRONG_ANSWER, null), ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT);

        verify(feedbackPort, times(2)).findByMessageIdAndReviewerMemberId(MESSAGE, REVIEWER);
        assertAudit("FAILURE");
    }

    @Test
    void controllerDeclaresTheFeedbackAuditAction() {
        var declarations = Arrays.stream(CsMessageFeedbackAdminController.class.getDeclaredMethods())
            .map(method -> method.getAnnotation(AdminAudited.class)).filter(annotation -> annotation != null).map(AdminAudited::action).toList();
        assertThat(declarations).containsExactly(SupportAdminAuditAction.CS_MESSAGE_FEEDBACK_CREATE.name());
        assertThat(SupportAdminAuditAction.CS_MESSAGE_FEEDBACK_CREATE.getTargetType()).isEqualTo("conversation");
    }

    @Test
    void improvementPageAddsStoredAiContentsFromOneBulkReadAndEncodesTheCursor() {
        var first = feedback(902, CONVERSATION, MESSAGE, "합성 메모");
        var second = feedback(901, CONVERSATION, MESSAGE + 1, null);
        var third = feedback(900, CONVERSATION + 5, MESSAGE + 2, null);
        when(feedbackPort.findForImprovement(any())).thenReturn(new Page(List.of(first, second, third), new Cursor(STORED_AT, 900)));
        when(messagePort.findByIdsAndAuthorType(anyCollection(), any())).thenReturn(List.of(
            aiMessage(MESSAGE, CONVERSATION, "저장된 [PHONE] 답변"),
            // 피드백과 다른 대화의 메시지 본문은 내지 않는다
            aiMessage(MESSAGE + 2, CONVERSATION, "다른 대화 답변")));

        var page = facade.readImprovements(FROM, TO, 3, null);

        var query = ArgumentCaptor.forClass(CsMessageFeedbackImprovementQuery.class);
        verify(feedbackPort).findForImprovement(query.capture());
        assertThat(query.getValue()).isEqualTo(new CsMessageFeedbackImprovementQuery(FROM_UTC, TO_UTC, 3, null));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> idsRead = ArgumentCaptor.forClass(Collection.class);
        verify(messagePort, times(1)).findByIdsAndAuthorType(idsRead.capture(), org.mockito.ArgumentMatchers.eq(MessageAuthorType.AI));
        assertThat(idsRead.getValue()).containsExactlyInAnyOrder(MESSAGE, MESSAGE + 1, MESSAGE + 2);
        assertThat(page.items()).extracting(item -> item.feedbackId()).containsExactly("902", "901", "900");
        assertThat(page.items()).extracting(item -> item.messageContent()).containsExactly("저장된 [PHONE] 답변", null, null);
        assertThat(page.items().getFirst().memo()).isEqualTo("합성 메모");
        assertThat(page.nextCursor()).isEqualTo(new CsMessageFeedbackImprovementCursor(STORED_AT, 900).encode());
    }

    @Test
    void nextPageCursorIsDecodedForTheSamePeriod() {
        when(feedbackPort.findForImprovement(any())).thenReturn(new Page(List.of(), null));

        var page = facade.readImprovements(FROM, TO, 20, new CsMessageFeedbackImprovementCursor(STORED_AT, 900).encode());

        var query = ArgumentCaptor.forClass(CsMessageFeedbackImprovementQuery.class);
        verify(feedbackPort).findForImprovement(query.capture());
        assertThat(query.getValue().after()).isEqualTo(new Cursor(STORED_AT, 900));
        assertThat(page.items()).isEmpty();
        assertThat(page.nextCursor()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"2026-12-01, 2026-12-01", "2026-12-02, 2026-12-01", "2026-01-01, 2026-04-04", "0001-01-01, 0001-01-05"})
    void invalidPeriodsAreRejectedBeforeTheStore(LocalDate from, LocalDate to) {
        assertCode(() -> facade.readImprovements(from, to, 20, null), ConversationErrorCode.INVALID_FEEDBACK_PERIOD);
        assertCode(() -> facade.readReasonSummary(from, to), ConversationErrorCode.INVALID_FEEDBACK_PERIOD);
        verifyNoInteractions(feedbackPort, messagePort);
    }

    @Test
    void ninetyTwoDaysIsTheLongestPeriod() {
        when(feedbackPort.findForImprovement(any())).thenReturn(new Page(List.of(), null));
        facade.readImprovements(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-04-03"), 20, null);
        verify(feedbackPort).findForImprovement(any());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 101, -1})
    void pageSizeOutsideOneToHundredIsRejected(int size) {
        assertCode(() -> facade.readImprovements(FROM, TO, size, null), ConversationErrorCode.INVALID_FEEDBACK_PAGE_SIZE);
        verifyNoInteractions(feedbackPort);
    }

    @Test
    void cursorOutsideThePeriodOrMalformedIsACursorError() {
        String outside = new CsMessageFeedbackImprovementCursor(TO_UTC, 900).encode();
        String before = new CsMessageFeedbackImprovementCursor(FROM_UTC.minusNanos(1_000), 900).encode();

        assertCode(() -> facade.readImprovements(FROM, TO, 20, outside), ConversationErrorCode.INVALID_FEEDBACK_CURSOR);
        assertCode(() -> facade.readImprovements(FROM, TO, 20, before), ConversationErrorCode.INVALID_FEEDBACK_CURSOR);
        assertCode(() -> facade.readImprovements(FROM, TO, 20, "not-a-cursor"), ConversationErrorCode.INVALID_FEEDBACK_CURSOR);
        assertCode(() -> facade.readImprovements(FROM, TO, 20, ""), ConversationErrorCode.INVALID_FEEDBACK_CURSOR);
        verifyNoInteractions(feedbackPort);
    }

    @Test
    void reasonSummaryKeepsTheRequestedDatesAndEveryReason() {
        when(feedbackPort.countByReason(new CsMessageFeedbackReasonSummaryQuery(FROM_UTC, TO_UTC)))
            .thenReturn(List.of(new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.POLICY_VIOLATION, 3, 2)));
        when(feedbackPort.countAll(new CsMessageFeedbackReasonSummaryQuery(FROM_UTC, TO_UTC))).thenReturn(new CsMessageFeedbackCountQueryResult(3, 2));

        var summary = facade.readReasonSummary(FROM, TO);

        assertThat(summary.from()).isEqualTo(FROM);
        assertThat(summary.to()).isEqualTo(TO);
        assertThat(summary.zone()).isEqualTo("Asia/Seoul");
        assertThat(summary.reasons()).extracting(count -> count.reason().code()).containsExactly("WRONG_ANSWER", "NO_EVIDENCE", "POLICY_VIOLATION");
        assertThat(summary.reasons()).extracting(count -> count.flaggedMessageCount()).containsExactly(0L, 0L, 2L);
        assertThat(summary.reasons()).extracting(count -> count.feedbackCount()).containsExactly(0L, 0L, 3L);
        assertThat(summary.flaggedMessageCount()).isEqualTo(2);
        assertThat(summary.feedbackCount()).isEqualTo(3);
    }

    @Test
    void storageFailuresOfTheReadsBecomeTheMetricsUnavailableCode() {
        when(feedbackPort.findForImprovement(any())).thenThrow(new DataAccessResourceFailureException("synthetic"));
        when(feedbackPort.countByReason(any())).thenThrow(new CannotCreateTransactionException("synthetic"));

        assertThatThrownBy(() -> facade.readImprovements(FROM, TO, 20, null)).isInstanceOfSatisfying(ConversationMetricsException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.UNAVAILABLE));
        assertThatThrownBy(() -> facade.readReasonSummary(FROM, TO)).isInstanceOfSatisfying(ConversationMetricsException.class,
            error -> assertThat(error.getErrorCode().getCode()).isEqualTo("SUPPORT_504"));
    }

    @Test
    void aiAnswersOfAMissingConversationAre404BeforeAnyMessageRead() {
        when(conversationPort.findById(CONVERSATION)).thenReturn(Optional.empty());

        assertCode(() -> facade.readAiAnswers(CONVERSATION, REVIEWER, 0, 20), ConversationErrorCode.NOT_FOUND);

        verifyNoInteractions(messagePort, feedbackPort);
    }

    @ParameterizedTest
    @CsvSource({"-1, 20, INVALID_MESSAGE_CURSOR", "5, 20, INVALID_MESSAGE_CURSOR", "0, 0, INVALID_MESSAGE_PAGE_SIZE", "0, 101, INVALID_MESSAGE_PAGE_SIZE",
        "-1, 0, INVALID_MESSAGE_CURSOR"})
    void aiAnswerCursorAndSizeUseTheAdminMessageListCodes(long cursor, int size, ConversationErrorCode code) {
        conversationWithLastSeq(4);

        assertCode(() -> facade.readAiAnswers(CONVERSATION, REVIEWER, cursor, size), code);

        verifyNoInteractions(messagePort, feedbackPort);
    }

    @Test
    void aiAnswersAtTheLastSequenceAreAnEmptyLastPageWithoutAStoreRead() {
        conversationWithLastSeq(4);

        var page = facade.readAiAnswers(CONVERSATION, REVIEWER, 4, 20);

        assertThat(page.answers()).isEmpty();
        assertThat(page.hasNext()).isFalse();
        assertThat(page.nextCursor()).isEqualTo(4);
        verifyNoInteractions(messagePort, feedbackPort);
    }

    @Test
    void aiAnswerPageReadsSizePlusOneAndAttachesOnlyTheReviewersOwnFeedbackFromOneBulkRead() {
        conversationWithLastSeq(9);
        when(messagePort.findByConversationIdAndAuthorTypeInSequenceRange(CONVERSATION, MessageAuthorType.AI, 1, 9, 3)).thenReturn(List.of(
            storedAi(MESSAGE, 2, 1_001L, "저장된 [PHONE] 답변"), storedAi(MESSAGE + 2, 4, 1_003L, "교환 안내"), storedAi(MESSAGE + 4, 6, 1_005L, "다음 페이지")));
        when(feedbackPort.findByMessageIdsAndReviewerMemberId(anyCollection(), org.mockito.ArgumentMatchers.eq(REVIEWER))).thenReturn(List.of(
            feedback(902, CONVERSATION, MESSAGE + 2, "합성 메모"),
            // 메시지와 다른 대화를 가리키는 행(직접 적재 · 이관)은 붙이지 않는다
            feedback(903, CONVERSATION + 5, MESSAGE, null)));

        var page = facade.readAiAnswers(CONVERSATION, REVIEWER, 1, 2);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> idsRead = ArgumentCaptor.forClass(Collection.class);
        verify(feedbackPort, times(1)).findByMessageIdsAndReviewerMemberId(idsRead.capture(), org.mockito.ArgumentMatchers.eq(REVIEWER));
        assertThat(idsRead.getValue()).containsExactly(MESSAGE, MESSAGE + 2);
        assertThat(page.hasNext()).isTrue();
        assertThat(page.nextCursor()).isEqualTo(4);
        assertThat(page.answers()).extracting(answer -> answer.messageId()).containsExactly("201", "203");
        assertThat(page.answers()).extracting(answer -> answer.seq()).containsExactly(2L, 4L);
        assertThat(page.answers()).extracting(answer -> answer.sourceCustomerMessageId()).containsExactly("1001", "1003");
        assertThat(page.answers()).extracting(answer -> answer.content()).containsExactly("저장된 [PHONE] 답변", "교환 안내");
        assertThat(page.answers().getFirst().createdAt()).isEqualTo(STORED_AT);
        assertThat(page.answers().getFirst().myFeedback()).isNull();
        assertThat(page.answers().getLast().myFeedback()).satisfies(mine -> {
            assertThat(mine.feedbackId()).isEqualTo("902");
            assertThat(mine.reason().code()).isEqualTo("WRONG_ANSWER");
            assertThat(mine.memo()).isEqualTo("합성 메모");
            assertThat(mine.createdAt()).isEqualTo(STORED_AT);
        });
        assertThat(audit.list).isEmpty();
    }

    @Test
    void aiAnswerPageWithoutAiMessagesKeepsTheCursorAndSkipsTheFeedbackRead() {
        conversationWithLastSeq(3);
        when(messagePort.findByConversationIdAndAuthorTypeInSequenceRange(CONVERSATION, MessageAuthorType.AI, 0, 3, 21)).thenReturn(List.of());

        var page = facade.readAiAnswers(CONVERSATION, REVIEWER, 0, 20);

        assertThat(page.answers()).isEmpty();
        assertThat(page.hasNext()).isFalse();
        assertThat(page.nextCursor()).isZero();
        verifyNoInteractions(feedbackPort);
    }

    @Test
    void aiAnswerStorageFailuresBecomeTheMetricsUnavailableCode() {
        conversationWithLastSeq(3);
        when(messagePort.findByConversationIdAndAuthorTypeInSequenceRange(CONVERSATION, MessageAuthorType.AI, 0, 3, 21))
            .thenThrow(new DataAccessResourceFailureException("synthetic"));
        assertThatThrownBy(() -> facade.readAiAnswers(CONVERSATION, REVIEWER, 0, 20)).isInstanceOfSatisfying(ConversationMetricsException.class,
            error -> assertThat(error.getErrorCode().getCode()).isEqualTo("SUPPORT_504"));

        when(conversationPort.findById(CONVERSATION)).thenThrow(new CannotCreateTransactionException("synthetic"));
        assertThatThrownBy(() -> facade.readAiAnswers(CONVERSATION, REVIEWER, 0, 20)).isInstanceOfSatisfying(ConversationMetricsException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.UNAVAILABLE));
    }

    private void conversationWithLastSeq(long lastSeq) {
        when(conversationPort.findById(CONVERSATION)).thenReturn(Optional.of(new Conversation(CONVERSATION, 5L, null, ConversationLocale.KO,
            ConversationChannel.WEB, ConversationStatus.AI_ACTIVE, lastSeq, 0L)));
    }

    private static MessageQueryResult storedAi(long id, long seq, long sourceCustomerMessageId, String content) {
        return new MessageQueryResult(new Message(id, CONVERSATION, seq, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, content,
            sourceCustomerMessageId), STORED_AT);
    }

    private com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackCreated create(
        CsMessageFeedbackReason reason, String memo) {
        return facade.create(CONVERSATION, MESSAGE, REVIEWER, reason, memo);
    }

    private void aiMessageExists() {
        when(messagePort.existsByIdAndConversationIdAndAuthorType(MESSAGE, CONVERSATION, MessageAuthorType.AI)).thenReturn(true);
    }

    private static CsMessageFeedbackQueryResult existing(CsMessageFeedbackReason reason, String maskedMemo) {
        return new CsMessageFeedbackQueryResult(new CsMessageFeedback(777L, CONVERSATION, MESSAGE, REVIEWER, reason, maskedMemo), STORED_AT);
    }

    private static CsMessageFeedbackQueryResult feedback(long id, long conversationId, long messageId, String memo) {
        return new CsMessageFeedbackQueryResult(new CsMessageFeedback(id, conversationId, messageId, REVIEWER, CsMessageFeedbackReason.WRONG_ANSWER, memo),
            STORED_AT);
    }

    private static Message aiMessage(long id, long conversationId, String content) {
        return new Message(id, conversationId, 2, MessageAuthorType.AI, null, null, MessageStatus.COMPLETED, null, content, 1L);
    }

    private void assertAudit(String result) {
        assertThat(audit.list).last().satisfies(event -> assertThat(event.getFormattedMessage()).isEqualTo(
            "action=CS_MESSAGE_FEEDBACK_CREATE actorMemberId=99 target=conversation:101 result=" + result));
    }

    private static void assertCode(Runnable call, ConversationErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ConversationException.class, error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }
}
