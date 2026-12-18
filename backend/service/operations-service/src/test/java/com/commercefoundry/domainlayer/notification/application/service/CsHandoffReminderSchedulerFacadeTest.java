package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffReminderLockPort;
import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffWaitingObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.CsHandoffReminderObservationProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.CsHandoffReminderProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffWaitingPage;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.global.properties.CsHandoffAlertProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 실제 원천 순회 Processor 와 Facade 의 순서 · 실패 경계(#471 PR-2b). 실제 DB 커밋 · 동시성은 CsHandoffAlertPersistence* 시험이 본다. */
@ExtendWith(OutputCaptureExtension.class)
class CsHandoffReminderSchedulerFacadeTest {
    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
    private static final Duration INTERVAL = Duration.ofMinutes(30);
    private static final List<Long> RECIPIENTS = List.of(7L, 8L);
    private static final String SECRET = "SENTINEL_REMOTE_BODY";
    private final CsHandoffWaitingObservationPort source = mock(CsHandoffWaitingObservationPort.class);
    private final NotificationRecipientPort recipients = mock(NotificationRecipientPort.class);
    private final CsHandoffReminderLockPort lock = mock(CsHandoffReminderLockPort.class);
    private final CsHandoffReminderProcessor reminders = mock(CsHandoffReminderProcessor.class);
    private final PaymentAnomalyAlertPushProcessor push = mock(PaymentAnomalyAlertPushProcessor.class);
    private final CsHandoffReminderObservationProcessor observations = new CsHandoffReminderObservationProcessor(source, recipients, lock);

    @BeforeEach
    void setup() {
        doAnswer(call -> {
            call.getArgument(0, Runnable.class).run();
            return null;
        }).when(lock).runLocked(any());
        when(recipients.findAllActiveAdminIds(AdminPermission.CS_READ)).thenReturn(RECIPIENTS);
        when(reminders.remind(anyLong(), anyList(), any(), any())).thenAnswer(call -> saved(call.getArgument(0, Long.class)));
    }

    @Test
    void doesNothingUnlessBothGatesAreOn() {
        facade(false, true, 10).observe();
        facade(true, false, 10).observe();
        verifyNoInteractions(lock, recipients, source, reminders, push);
    }

    @Test
    void remindsDueConversationsWithTheIntervalWindowAndPushesEachAfterCommit() {
        when(source.observe(30, 100, null)).thenReturn(new CsHandoffWaitingPage(NOW, List.of(
            waiting(1, NOW.minus(Duration.ofHours(3))),       // 상한(120분) 지남
            waiting(2, NOW.minus(Duration.ofMinutes(45))),
            waiting(3, NOW.minus(INTERVAL)),
            new CsHandoffWaitingPage.Waiting(4, NOW.minus(Duration.ofDays(3)), NOW.minus(Duration.ofMinutes(45)))), false)); // 이관 뒤 기본 포기 시간(3일)

        facade(true, true, 10).observe();

        var order = inOrder(lock, recipients, source, reminders, push);
        order.verify(lock).runLocked(any());
        order.verify(recipients).findAllActiveAdminIds(AdminPermission.CS_READ);
        order.verify(source).observe(30, 100, null);
        order.verify(reminders).remind(2, RECIPIENTS, NOW, INTERVAL);
        order.verify(push).enqueue(saved(2));
        order.verify(reminders).remind(3, RECIPIENTS, NOW, INTERVAL);
        order.verify(push).enqueue(saved(3));
        verify(reminders, never()).remind(eq(1L), anyList(), any(), any());
        verify(reminders, never()).remind(eq(4L), anyList(), any(), any());
    }

    @Test
    void followsTheCursorUntilHasMoreIsFalse() {
        var page1 = new CsHandoffWaitingPage(NOW, List.of(waiting(5, NOW.minus(Duration.ofMinutes(40)))), true);
        var page2 = new CsHandoffWaitingPage(NOW.plusSeconds(1), List.of(waiting(6, NOW.minus(Duration.ofMinutes(35)))), true);
        var page3 = new CsHandoffWaitingPage(NOW.plusSeconds(2), List.of(), false);
        when(source.observe(30, 100, null)).thenReturn(page1);
        when(source.observe(30, 100, page1.nextCursor())).thenReturn(page2);
        when(source.observe(30, 100, page2.nextCursor())).thenReturn(page3);

        facade(true, true, 10).observe();

        verify(source, times(3)).observe(anyInt(), anyInt(), any());
        verify(reminders).remind(5, RECIPIENTS, NOW, INTERVAL);
        verify(reminders).remind(6, RECIPIENTS, NOW, INTERVAL);
    }

    @Test
    void stopsAtMaxPagesWithOneWarningAndStillRemindsWhatItRead(CapturedOutput output) {
        var page1 = new CsHandoffWaitingPage(NOW, List.of(waiting(5, NOW.minus(Duration.ofMinutes(40)))), true);
        var page2 = new CsHandoffWaitingPage(NOW, List.of(waiting(6, NOW.minus(Duration.ofMinutes(35)))), true);
        when(source.observe(30, 100, null)).thenReturn(page1);
        when(source.observe(30, 100, page1.nextCursor())).thenReturn(page2);

        facade(true, true, 2).observe();

        verify(source, times(2)).observe(anyInt(), anyInt(), any());
        verify(reminders).remind(5, RECIPIENTS, NOW, INTERVAL);
        verify(reminders).remind(6, RECIPIENTS, NOW, INTERVAL);
        assertThat(output).containsOnlyOnce("cs_handoff_reminder_truncated reason=page_limit maxPages=2");
    }

    @Test
    void observationFailureOnAnyPageStoresNothing(CapturedOutput output) {
        var page1 = new CsHandoffWaitingPage(NOW, List.of(waiting(5, NOW.minus(Duration.ofMinutes(40)))), true);
        when(source.observe(30, 100, null)).thenReturn(page1);
        when(source.observe(30, 100, page1.nextCursor())).thenThrow(new IllegalStateException(SECRET));

        facade(true, true, 10).observe();

        verifyNoInteractions(reminders, push);
        assertThat(output).contains("cs_handoff_reminder_failed reason=observation").doesNotContain(SECRET);
    }

    @Test
    void recipientFailureReadsNoObservationAndStoresNothing(CapturedOutput output) {
        when(recipients.findAllActiveAdminIds(AdminPermission.CS_READ)).thenThrow(new IllegalStateException(SECRET));

        facade(true, true, 10).observe();

        verifyNoInteractions(source, reminders, push);
        assertThat(output).contains("cs_handoff_reminder_failed reason=recipient").doesNotContain(SECRET);
    }

    @Test
    void closedBusinessHoursEmptyPageRemindsNobody() {
        when(source.observe(30, 100, null)).thenReturn(new CsHandoffWaitingPage(NOW, List.of(), false));

        facade(true, true, 10).observe();

        verify(source).observe(30, 100, null);
        verifyNoInteractions(reminders, push);
    }

    @Test
    void lockFailureIsAFixedReason(CapturedOutput output) {
        doThrow(new IllegalStateException(SECRET)).when(lock).runLocked(any());

        assertThatCode(() -> facade(true, true, 10).observe()).doesNotThrowAnyException();

        verifyNoInteractions(recipients, source, reminders);
        assertThat(output).contains("cs_handoff_reminder_failed reason=lock").doesNotContain(SECRET);
    }

    /** 락을 얻은 뒤의 예상 밖 예외(여기서는 원천 순회 Processor 가 빈 페이지 목록을 준 계약 위반)는 락 실패와 다른 고정 사유다. */
    @Test
    void unexpectedFailureAfterTheLockIsNotReportedAsALockFailure(CapturedOutput output) {
        var brokenObservations = mock(CsHandoffReminderObservationProcessor.class);
        doAnswer(call -> {
            call.getArgument(0, Runnable.class).run();
            return null;
        }).when(brokenObservations).runLocked(any());
        when(brokenObservations.recipients()).thenReturn(RECIPIENTS);
        when(brokenObservations.scan(anyInt(), anyInt(), anyInt())).thenReturn(List.of());

        assertThatCode(() -> facade(brokenObservations, true, true, 10).observe()).doesNotThrowAnyException();

        verifyNoInteractions(reminders, push);
        assertThat(output).contains("cs_handoff_reminder_failed reason=unexpected").doesNotContain("reason=lock");
    }

    /** 페이지 크기 · 페이지 수가 관측 API · 절대 상한 밖이면 원천을 부르지 않고 거절한다. */
    @ParameterizedTest
    @CsvSource({"0,1", "101,1", "100,0", "100,51"})
    void scanRejectsOutOfRangeArgumentsWithoutCallingTheSource(int pageSize, int maxPages) {
        assertThatThrownBy(() -> observations.scan(30, pageSize, maxPages)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(source);
    }

    /** 한 대화의 저장 실패 · 이미 간격 안에 알림 · 전달 실패는 그 대화에서 끝나고 다음 대화로 간다. */
    @Test
    void oneConversationsFailureDoesNotStopTheOthers(CapturedOutput output) {
        when(source.observe(30, 100, null)).thenReturn(new CsHandoffWaitingPage(NOW, List.of(
            waiting(2, NOW.minus(Duration.ofMinutes(45))),
            waiting(3, NOW.minus(Duration.ofMinutes(44))),
            waiting(4, NOW.minus(Duration.ofMinutes(43))),
            waiting(5, NOW.minus(Duration.ofMinutes(42)))), false));
        doThrow(new IllegalStateException(SECRET)).when(reminders).remind(eq(2L), anyList(), any(), any());
        doReturn(List.of()).when(reminders).remind(eq(3L), anyList(), any(), any());
        doThrow(new IllegalStateException(SECRET)).when(push).enqueue(saved(4));

        facade(true, true, 10).observe();

        verify(reminders).remind(5, RECIPIENTS, NOW, INTERVAL);
        verify(push).enqueue(saved(4));
        verify(push).enqueue(saved(5));
        verifyNoMoreInteractions(push);
        assertThat(output).contains("cs_handoff_reminder_failed reason=storage conversations=1", "cs_handoff_reminder_push_unavailable conversations=1",
            "cs_handoff_reminder_sent conversations=2 candidates=4").doesNotContain(SECRET);
    }

    private CsHandoffReminderSchedulerFacade facade(boolean alertEnabled, boolean reminderEnabled, int maxPages) {
        return facade(observations, alertEnabled, reminderEnabled, maxPages);
    }

    private CsHandoffReminderSchedulerFacade facade(CsHandoffReminderObservationProcessor processor, boolean alertEnabled, boolean reminderEnabled,
                                                    int maxPages) {
        var reminder = new CsHandoffAlertProperties.Reminder(reminderEnabled, INTERVAL, 3, null, null, null, 100, maxPages, null);
        var properties = new CsHandoffAlertProperties(alertEnabled, Duration.ofMinutes(10), reminder);
        return new CsHandoffReminderSchedulerFacade(processor, reminders, push, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CsHandoffWaitingPage.Waiting waiting(long conversationId, Instant waitingSince) {
        return new CsHandoffWaitingPage.Waiting(conversationId, waitingSince.minusSeconds(60), waitingSince);
    }

    private static List<Notification> saved(long conversationId) {
        return List.of(Notification.create(conversationId, new NotificationRequest(NotificationKind.CS_HANDOFF, NotificationSeverity.WARNING, "t",
            "/admin/support/conversations/" + conversationId, 7, "CS_HANDOFF_REMINDER", conversationId)));
    }
}
