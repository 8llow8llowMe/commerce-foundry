package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackReasonCountInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackReasonSummaryInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonCountQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackReasonSummaryQuery;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 운영자 피드백 사유별 집계의 애플리케이션 조회 경계(#472) — 입력 위반 번역, 같은 스냅숏의 두 집계, 누락 사유 0 채움과 선언 순서. */
class CsMessageFeedbackReasonSummaryFacadeTest {

    private static final Instant FROM = Instant.parse("2026-11-30T15:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-01T15:00:00.0000005Z");

    private CsMessageFeedbackRepositoryPort port;
    private CsMessageFeedbackReasonSummaryFacade facade;

    @BeforeEach
    void setUp() {
        port = mock(CsMessageFeedbackRepositoryPort.class);
        facade = new CsMessageFeedbackReasonSummaryFacade(new CsMessageFeedbackProcessor(port));
    }

    @Test
    void everyReasonIsReportedInDeclarationOrderWithMissingReasonsAsZero() {
        var query = new CsMessageFeedbackReasonSummaryQuery(FROM, TO);
        // 저장소는 행이 있는 사유만 순서 없이 돌려준다
        when(port.countByReason(query)).thenReturn(List.of(
            new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.POLICY_VIOLATION, 3, 2),
            new CsMessageFeedbackReasonCountQueryResult(CsMessageFeedbackReason.WRONG_ANSWER, 2, 2)));
        when(port.countAll(query)).thenReturn(new CsMessageFeedbackCountQueryResult(5, 3));

        var summary = facade.read(FROM, TO);

        var order = inOrder(port);
        order.verify(port).countByReason(query);
        order.verify(port).countAll(query);
        verifyNoMoreInteractions(port);
        assertThat(summary).isEqualTo(new CsMessageFeedbackReasonSummaryInfo(FROM, TO, List.of(
            new CsMessageFeedbackReasonCountInfo(CsMessageFeedbackReason.WRONG_ANSWER, 2, 2),
            new CsMessageFeedbackReasonCountInfo(CsMessageFeedbackReason.NO_EVIDENCE, 0, 0),
            new CsMessageFeedbackReasonCountInfo(CsMessageFeedbackReason.POLICY_VIOLATION, 3, 2)), 5, 3));
        // 전체 서로 다른 메시지 수는 사유별 합과 따로 읽는다 — 한 메시지가 여러 사유를 받으면 합보다 작다
        assertThat(summary.flaggedMessageCount()).isLessThan(summary.reasons().stream().mapToLong(CsMessageFeedbackReasonCountInfo::flaggedMessageCount).sum());
    }

    @Test
    void anEmptyPeriodListsEveryReasonWithExplicitZeros() {
        when(port.countByReason(any())).thenReturn(List.of());
        when(port.countAll(any())).thenReturn(new CsMessageFeedbackCountQueryResult(0, 0));

        var summary = facade.read(FROM, TO);

        assertThat(summary.reasons()).extracting(CsMessageFeedbackReasonCountInfo::reason).containsExactly(CsMessageFeedbackReason.values());
        assertThat(summary.reasons()).allSatisfy(reason -> {
            assertThat(reason.feedbackCount()).isZero();
            assertThat(reason.flaggedMessageCount()).isZero();
        });
        assertThat(summary.feedbackCount()).isZero();
        assertThat(summary.flaggedMessageCount()).isZero();
        assertThat(summary.from()).isEqualTo(FROM);
        assertThat(summary.to()).isEqualTo(TO);
    }

    @Test
    void invalidPeriodIsRejectedAsBadRequestBeforeTheRepository() {
        Instant beforeYearOne = Instant.parse("0000-12-31T23:59:59Z");
        Instant afterYear9999 = Instant.parse("9999-12-31T23:59:59.999999Z").plusNanos(1_000);

        assertInvalid(() -> facade.read(null, TO));
        assertInvalid(() -> facade.read(FROM, null));
        assertInvalid(() -> facade.read(beforeYearOne, TO));
        assertInvalid(() -> facade.read(FROM, afterYear9999));
        assertInvalid(() -> facade.read(FROM, FROM));
        assertInvalid(() -> facade.read(TO, FROM));
        verifyNoInteractions(port);
    }

    @Test
    void periodEdgesOfTheStorableRangeAreAcceptedWithoutAnUpperLimit() {
        Instant first = Instant.parse("0001-01-01T00:00:00Z");
        Instant last = Instant.parse("9999-12-31T23:59:59.999999Z");
        var query = new CsMessageFeedbackReasonSummaryQuery(first, last);
        when(port.countByReason(query)).thenReturn(List.of());
        when(port.countAll(query)).thenReturn(new CsMessageFeedbackCountQueryResult(0, 0));

        assertThat(facade.read(first, last).reasons()).hasSize(CsMessageFeedbackReason.values().length);
    }

    @Test
    void bothCountsShareOneRepeatableReadOnlySnapshot() throws NoSuchMethodException {
        Method method = CsMessageFeedbackProcessor.class.getMethod("readReasonSummary", Instant.class, Instant.class);
        Transactional transactional = method.getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
        assertThat(transactional.readOnly()).isTrue();
        assertThat(transactional.isolation()).isEqualTo(Isolation.REPEATABLE_READ);
        assertThat(transactional.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    void resultModelCarriesNoMemoOrIdentifiers() {
        assertThat(Arrays.stream(CsMessageFeedbackReasonSummaryInfo.class.getRecordComponents()).map(RecordComponent::getName))
            .containsExactly("from", "to", "reasons", "feedbackCount", "flaggedMessageCount");
        assertThat(Arrays.stream(CsMessageFeedbackReasonCountInfo.class.getRecordComponents()).map(RecordComponent::getName))
            .containsExactly("reason", "feedbackCount", "flaggedMessageCount");
    }

    private static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ConversationException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ConversationErrorCode.INVALID_REQUEST));
    }
}
