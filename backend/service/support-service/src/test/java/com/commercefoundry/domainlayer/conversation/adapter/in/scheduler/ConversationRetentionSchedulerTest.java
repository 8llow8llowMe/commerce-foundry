package com.commercefoundry.domainlayer.conversation.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo.Counts;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationRetentionSchedulerUseCase;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import com.commercefoundry.global.config.SupportRetentionLock;
import com.commercefoundry.global.properties.SupportRetentionProperties;
import com.commercefoundry.global.properties.SupportRetentionProperties.Mode;
import com.commercefoundry.global.properties.SupportRetentionProperties.RetentionPeriod;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 상담 본문 보존 정리의 실행 고리(#470) — 모드 · 묶음 잇기 · 상한 · 실패 멈춤 · 락과 로그에 남기는 것. */
@ExtendWith(OutputCaptureExtension.class)
class ConversationRetentionSchedulerTest {

    private static final Instant NOW = Instant.parse("2030-06-15T00:00:00Z");
    private static final RetentionPeriod PERIOD = new RetentionPeriod(Period.ofYears(3), Period.ofYears(1), Period.ofDays(30));
    private static final ConversationRetentionCutoffs CUTOFFS =
        ConversationRetentionCutoffs.at(NOW, Period.ofYears(3), Period.ofYears(1), Period.ofDays(30));
    private static final Duration MAX_RUN_TIME = Duration.ofMinutes(10);
    private static final long CONVERSATION_ID = 470_123_456_789L;
    private static final String SECRET = "합성 본문 synthetic body member=98765 conversation=470123456789";

    private final ConversationRetentionSchedulerUseCase useCase = mock(ConversationRetentionSchedulerUseCase.class);
    private final SupportRetentionLock lock = mock(SupportRetentionLock.class);
    private final Clock clock = mock(Clock.class);

    @BeforeEach
    void acquireTheLock() {
        given(clock.instant()).willReturn(NOW);
        given(lock.runIfAcquired(any(), any())).willAnswer(call -> {
            call.getArgument(1, Runnable.class).run();
            return true;
        });
    }

    @Test
    @DisplayName("미리보기는 지우는 유스케이스를 부르지 않고, 지울 대화 수 상한을 넘어도 끝까지 센다")
    void previewNeverErases(CapturedOutput output) {
        given(useCase.countUndated()).willReturn(4L);
        given(useCase.previewBatch(CUTOFFS, 0, 2)).willReturn(batch(20, true, new Counts(5, 1, 1, 0, 0, 0)));
        given(useCase.previewBatch(CUTOFFS, 20, 2)).willReturn(batch(30, true, new Counts(6, 0, 1, 1, 0, 0)));
        given(useCase.previewBatch(CUTOFFS, 30, 2)).willReturn(batch(31, false, new Counts(0, 0, 0, 0, 1, 0)));

        scheduler(null, 2, 1).cleanUp();

        verify(useCase, never()).eraseBatch(any(), anyLong(), anyInt());
        assertThat(output).contains("INFO").contains("support retention finished. mode=PREVIEW, complete=true, stop=EXHAUSTED, conversations=4, messages=11, "
            + "disputeRecords=1, memberInquiries=2, guestInquiries=1, retained=1, locked=0, undated=4");
    }

    @Test
    @DisplayName("지우기는 실행을 시작할 때 정한 경계로 커서를 이어 후보가 없을 때까지 돈다")
    void erasesUntilExhaustedWithOneCutoff(CapturedOutput output) {
        given(clock.instant()).willReturn(NOW, NOW.plusSeconds(1), NOW.plusSeconds(2), NOW.plusSeconds(3));
        given(useCase.eraseBatch(CUTOFFS, 0, 2)).willReturn(batch(20, true, new Counts(5, 1, 1, 0, 0, 0)));
        given(useCase.eraseBatch(CUTOFFS, 20, 2)).willReturn(batch(29, false, new Counts(1, 0, 0, 1, 0, 0)));

        scheduler(Mode.ERASE, 2, 100).cleanUp();

        var order = inOrder(useCase);
        order.verify(useCase).eraseBatch(CUTOFFS, 0, 2);
        order.verify(useCase).eraseBatch(CUTOFFS, 20, 2);
        order.verify(useCase).countUndated();
        verifyNoMoreInteractions(useCase);
        verify(lock).runIfAcquired(eq(MAX_RUN_TIME.plusMinutes(5)), any());
        assertThat(output).contains("support retention finished. mode=ERASE, complete=true, stop=EXHAUSTED, conversations=3, messages=6, "
            + "disputeRecords=1, memberInquiries=1, guestInquiries=1, retained=0, locked=0, undated=0");
    }

    @Test
    @DisplayName("지운 대화 수가 상한에 닿으면 다음 묶음을 시작하지 않고 complete=false 로 끝낸다")
    void stopsAtTheConversationLimit(CapturedOutput output) {
        given(useCase.eraseBatch(CUTOFFS, 0, 2)).willReturn(batch(20, true, new Counts(2, 2, 0, 0, 0, 0)));
        given(useCase.eraseBatch(CUTOFFS, 20, 2)).willReturn(batch(22, true, new Counts(2, 2, 0, 0, 0, 0)));

        scheduler(Mode.ERASE, 2, 3).cleanUp();

        verify(useCase, never()).eraseBatch(any(), eq(22L), anyInt());
        assertThat(output).contains("complete=false, stop=CONVERSATION_LIMIT, conversations=4, messages=4,");
    }

    @Test
    @DisplayName("종료 기록 없는 대화 집계가 실패해도 정리는 끝까지 돌고 undated=-1 로 남긴다")
    void undatedCountFailureDoesNotStopTheCleanUp(CapturedOutput output) {
        given(useCase.eraseBatch(CUTOFFS, 0, 2)).willReturn(batch(20, false, new Counts(2, 1, 0, 0, 0, 0)));
        willThrow(new IllegalStateException(SECRET)).given(useCase).countUndated();

        scheduler(Mode.ERASE, 2, 100).cleanUp();

        assertThat(output).contains("complete=true, stop=EXHAUSTED, conversations=1, messages=2,").contains("undated=-1");
        assertNothingPrivate(output);
    }

    @Test
    @DisplayName("시간 상한에 닿으면 다음 묶음을 시작하지 않고 complete=false 로 경고한다")
    void stopsAtTheTimeLimit(CapturedOutput output) {
        given(clock.instant()).willReturn(NOW, NOW.plus(MAX_RUN_TIME).minusMillis(1), NOW.plus(MAX_RUN_TIME));
        given(useCase.eraseBatch(CUTOFFS, 0, 2)).willReturn(batch(20, true, new Counts(2, 0, 2, 0, 0, 0)));

        scheduler(Mode.ERASE, 2, 100).cleanUp();

        verify(useCase, never()).eraseBatch(any(), eq(20L), anyInt());
        assertThat(output).contains("WARN").contains("complete=false, stop=TIME_LIMIT, conversations=2, messages=2,");
    }

    @Test
    @DisplayName("묶음이 실패하면 멈추고, 앞 묶음의 건수와 예외 종류만 남긴다")
    void stopsAtTheFirstFailure(CapturedOutput output) {
        given(useCase.eraseBatch(CUTOFFS, 0, 2)).willReturn(batch(CONVERSATION_ID, true, new Counts(3, 2, 0, 0, 0, 0)));
        willThrow(new IllegalStateException(SECRET, new IllegalArgumentException(SECRET))).given(useCase).eraseBatch(CUTOFFS, CONVERSATION_ID, 2);

        scheduler(Mode.ERASE, 2, 100).cleanUp();

        verify(useCase).eraseBatch(CUTOFFS, 0, 2);
        verify(useCase).eraseBatch(CUTOFFS, CONVERSATION_ID, 2);
        assertThat(output).contains("ERROR").contains("complete=false, stop=FAILED, conversations=2, messages=3,").contains("IllegalStateException");
        assertNothingPrivate(output);
    }

    @Test
    @DisplayName("정상 실행 로그에는 커서로 쓴 대화 아이디가 없다")
    void successfulLogsHaveNoConversationId(CapturedOutput output) {
        given(useCase.previewBatch(any(), anyLong(), anyInt())).willReturn(batch(CONVERSATION_ID, false, Counts.ZERO));

        scheduler(Mode.PREVIEW, 2, 100).cleanUp();

        assertThat(output).contains("complete=true");
        assertNothingPrivate(output);
    }

    @Test
    @DisplayName("락을 얻지 못하면 아무것도 하지 않고, 락 저장소가 실패해도 예외 메시지를 남기지 않는다")
    void doesNothingWithoutTheLock(CapturedOutput output) {
        willReturn(false).given(lock).runIfAcquired(any(), any());
        scheduler(Mode.ERASE, 2, 100).cleanUp();
        assertThat(output).contains("support retention skipped. reason=already-running").doesNotContain("finished");

        willThrow(new IllegalStateException(SECRET)).given(lock).runIfAcquired(any(), any());
        scheduler(Mode.ERASE, 2, 100).cleanUp();
        assertThat(output).contains("support retention lock failed. error=IllegalStateException");

        verifyNoInteractions(useCase);
        assertNothingPrivate(output);
    }

    private ConversationRetentionScheduler scheduler(Mode mode, int batchSize, int maxConversations) {
        return new ConversationRetentionScheduler(useCase, lock,
            new SupportRetentionProperties(mode, "0 20 4 * * *", PERIOD, batchSize, maxConversations, MAX_RUN_TIME), clock);
    }

    private static ConversationRetentionBatchInfo batch(long lastConversationId, boolean hasMore, Counts counts) {
        return new ConversationRetentionBatchInfo(lastConversationId, hasMore, counts);
    }

    private static void assertNothingPrivate(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain("합성 본문", "synthetic body", "98765", Long.toString(CONVERSATION_ID))
            .doesNotContainPattern(Pattern.compile("(?i)(conversationId|memberId)="));
    }
}
