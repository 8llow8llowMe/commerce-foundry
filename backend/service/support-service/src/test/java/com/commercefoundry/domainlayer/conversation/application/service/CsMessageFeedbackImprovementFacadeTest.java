package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementInfo;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort.Page;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackImprovementQuery.Cursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 운영자 피드백 개선 목록의 애플리케이션 조회 경계(#472) — 저장소 한 번 위임, 운영자 식별자 제외, 커서 왕복, 입력 위반 번역. */
class CsMessageFeedbackImprovementFacadeTest {

    private static final Instant FROM = Instant.parse("2026-11-30T15:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-01T15:00:00Z");
    private static final Instant NEWER = Instant.parse("2026-12-01T03:00:00.000002Z");
    private static final Instant OLDER = Instant.parse("2026-12-01T03:00:00.000001Z");
    private static final long REVIEWER = 77L;

    private CsMessageFeedbackRepositoryPort port;
    private CsMessageFeedbackImprovementFacade facade;

    @BeforeEach
    void setUp() {
        port = mock(CsMessageFeedbackRepositoryPort.class);
        facade = new CsMessageFeedbackImprovementFacade(new CsMessageFeedbackProcessor(port));
    }

    @Test
    void firstPageDelegatesOnceAndMapsRowsWithoutTheReviewer() {
        var newer = row(902, 12, 22, CsMessageFeedbackReason.POLICY_VIOLATION, "합성 [PHONE] 메모", NEWER);
        var older = row(901, 11, 21, CsMessageFeedbackReason.WRONG_ANSWER, null, OLDER);
        when(port.findForImprovement(any())).thenReturn(new Page(List.of(newer, older), new Cursor(OLDER, 901)));

        var page = facade.read(FROM, TO, 2, null);

        var query = ArgumentCaptor.forClass(CsMessageFeedbackImprovementQuery.class);
        verify(port).findForImprovement(query.capture());
        assertThat(query.getValue()).isEqualTo(new CsMessageFeedbackImprovementQuery(FROM, TO, 2, null));
        assertThat(page.items()).containsExactly(
            new CsMessageFeedbackImprovementInfo(902, 12, 22, CsMessageFeedbackReason.POLICY_VIOLATION, "합성 [PHONE] 메모", NEWER),
            new CsMessageFeedbackImprovementInfo(901, 11, 21, CsMessageFeedbackReason.WRONG_ANSWER, null, OLDER));
        assertThat(page.nextCursor()).isEqualTo(new CsMessageFeedbackImprovementCursor(OLDER, 901));
        assertThat(page.hasNext()).isTrue();
    }

    @Test
    void resultModelCarriesNoReviewerAndToStringOmitsTheMemo() {
        assertThat(Arrays.stream(CsMessageFeedbackImprovementInfo.class.getRecordComponents()).map(RecordComponent::getName))
            .doesNotContain("reviewerMemberId");
        var info = new CsMessageFeedbackImprovementInfo(901, 11, 21, CsMessageFeedbackReason.NO_EVIDENCE, "합성 [EMAIL] 메모", OLDER);
        assertThat(info.toString()).doesNotContain("합성").doesNotContain(String.valueOf(REVIEWER));
    }

    @Test
    void nextPageReusesThePeriodAndPassesTheReturnedCursorBack() {
        when(port.findForImprovement(any())).thenReturn(new Page(List.of(), null));

        var page = facade.read(FROM, TO, 100, new CsMessageFeedbackImprovementCursor(OLDER, 901));

        verify(port).findForImprovement(new CsMessageFeedbackImprovementQuery(FROM, TO, 100, new Cursor(OLDER, 901)));
        assertThat(page.items()).isEmpty();
        assertThat(page.nextCursor()).isNull();
        assertThat(page.hasNext()).isFalse();
    }

    @Test
    void invalidPeriodSizeOrCursorIsRejectedAsBadRequestBeforeTheRepository() {
        Instant beforeYearOne = Instant.parse("0000-12-31T23:59:59Z");
        Instant afterYear9999 = Instant.parse("9999-12-31T23:59:59.999999Z").plusNanos(1_000);

        assertInvalid(() -> facade.read(null, TO, 1, null));
        assertInvalid(() -> facade.read(FROM, null, 1, null));
        assertInvalid(() -> facade.read(beforeYearOne, TO, 1, null));
        assertInvalid(() -> facade.read(FROM, afterYear9999, 1, null));
        assertInvalid(() -> facade.read(FROM, FROM, 1, null));
        assertInvalid(() -> facade.read(TO, FROM, 1, null));
        assertInvalid(() -> facade.read(FROM, TO, 0, null));
        assertInvalid(() -> facade.read(FROM, TO, CsMessageFeedbackImprovementQuery.MAX_PAGE_SIZE + 1, null));
        assertInvalid(() -> facade.read(FROM, TO, 1, new CsMessageFeedbackImprovementCursor(null, 1)));
        assertInvalid(() -> facade.read(FROM, TO, 1, new CsMessageFeedbackImprovementCursor(OLDER, 0)));
        assertInvalid(() -> facade.read(FROM, TO, 1, new CsMessageFeedbackImprovementCursor(OLDER.plusNanos(1), 901)));
        assertInvalid(() -> facade.read(FROM, TO, 1, new CsMessageFeedbackImprovementCursor(FROM.minusNanos(1_000), 901)));
        assertInvalid(() -> facade.read(FROM, TO, 1, new CsMessageFeedbackImprovementCursor(TO, 901)));
        verifyNoInteractions(port);
    }

    @Test
    void periodEdgesOfTheStorableRangeAreAccepted() {
        Instant first = Instant.parse("0001-01-01T00:00:00Z");
        Instant last = Instant.parse("9999-12-31T23:59:59.999999Z");
        when(port.findForImprovement(any())).thenReturn(new Page(List.of(), null));

        assertThat(facade.read(first, last, 1, null).items()).isEmpty();
        verify(port).findForImprovement(new CsMessageFeedbackImprovementQuery(first, last, 1, null));
    }

    private static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ConversationException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ConversationErrorCode.INVALID_REQUEST));
    }

    private static CsMessageFeedbackQueryResult row(long id, long conversationId, long messageId, CsMessageFeedbackReason reason,
                                                    String memo, Instant createdAt) {
        return new CsMessageFeedbackQueryResult(new CsMessageFeedback(id, conversationId, messageId, REVIEWER, reason, memo), createdAt);
    }
}
