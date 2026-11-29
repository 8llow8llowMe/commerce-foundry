package com.commercefoundry.domainlayer.notification.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.application.info.RefundRecordingObservationInfo;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OutboxAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.RefundRecordingAlertPushPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import com.commercefoundry.global.properties.RefundRecordingAlertProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 환불 기록 연속 실패 이상 알림 판정 (#727) — 1건이면 즉시 WARNING · 해소 INFO · 억제 · 관측 거부 시 상태 보존 · 문구에 식별자 없음. */
class RefundRecordingAlertStateProcessorTest {

    private static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");
    private final OutboxAlertStatePort states = mock(OutboxAlertStatePort.class);
    private final NotificationRepositoryPort notifications = mock(NotificationRepositoryPort.class);
    private final RefundRecordingAlertPushPort push = mock(RefundRecordingAlertPushPort.class);
    private final List<Notification> inserted = new ArrayList<>();
    private final RefundRecordingAlertStateProcessor processor = new RefundRecordingAlertStateProcessor(states, notifications, push,
        new SnowflakeIdGenerator(1, 1), Clock.fixed(NOW, ZoneOffset.UTC), new RefundRecordingAlertProperties(true, null, null, null, null, null),
        () -> 0L);

    @BeforeEach
    void setUp() {
        TransactionSynchronizationManager.initSynchronization();
        when(states.findLocked(anyString())).thenReturn(Optional.empty());
        when(notifications.insert(any())).thenAnswer(invocation -> {
            Notification notification = invocation.getArgument(0);
            inserted.add(notification);
            return notification;
        });
    }

    @AfterEach
    void tearDown() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    private void accept(long stuck, Instant oldest) {
        processor.accept(new RefundRecordingObservationInfo(NOW, 3, stuck, oldest), List.of(7L, 8L), NOW, NOW, 0);
    }

    private static OutboxAlertState active(Instant observed) {
        return new OutboxAlertState(OutboxAlertState.Status.ACTIVE, observed, observed, observed, observed);
    }

    @Test
    void zeroBeforeAnyIncidentStoresWatermarkWithoutNotification() {
        accept(0, null);

        verify(states).findLocked(OutboxAlertStatePort.REFUND_RECORDING);
        verify(states).save(eq(OutboxAlertStatePort.REFUND_RECORDING), any(), eq(true));
        assertThat(inserted).isEmpty();
    }

    @Test
    void oneStuckClaimRaisesWarningForEveryAdminImmediatelyAndPushesAfterCommit() {
        accept(1, NOW.minusSeconds(1));

        assertThat(inserted).hasSize(2).allSatisfy(notification -> {
            assertThat(notification.kind()).isEqualTo(NotificationKind.ANOMALY);
            assertThat(notification.severity()).isEqualTo(NotificationSeverity.WARNING);
            assertThat(notification.linkPath()).isEqualTo("/admin/claims");
            assertThat(notification.sourceType()).isEqualTo("REFUND_RECORDING_ALERT");
            assertThat(notification.title()).isEqualTo(RefundRecordingAlertStateProcessor.STALLED).doesNotContainPattern("[0-9]");
        });
        verify(push, never()).enqueue(anyList());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(push).enqueue(inserted);
    }

    @Test
    void freshZeroResolvesActiveIncidentOnceWithInfo() {
        when(states.findLocked(OutboxAlertStatePort.REFUND_RECORDING)).thenReturn(Optional.of(active(NOW.minusSeconds(60))));

        accept(0, null);

        assertThat(inserted).hasSize(2).allSatisfy(notification -> {
            assertThat(notification.severity()).isEqualTo(NotificationSeverity.INFO);
            assertThat(notification.title()).isEqualTo(RefundRecordingAlertStateProcessor.RECOVERED);
        });
        verify(states).save(eq(OutboxAlertStatePort.REFUND_RECORDING), any(), eq(false));
    }

    @Test
    void continuingIncidentIsSuppressedWithinOneHourButWatermarkAdvances() {
        when(states.findLocked(OutboxAlertStatePort.REFUND_RECORDING)).thenReturn(Optional.of(active(NOW.minusSeconds(60))));

        accept(2, NOW.minusSeconds(3600));

        assertThat(inserted).isEmpty();
        verify(states).save(eq(OutboxAlertStatePort.REFUND_RECORDING), any(), eq(false));
    }

    @Test
    void staleOrRepeatedObservationPreservesState() {
        when(states.findLocked(OutboxAlertStatePort.REFUND_RECORDING))
            .thenReturn(Optional.of(new OutboxAlertState(OutboxAlertState.Status.NORMAL, NOW, NOW, null, null)));

        accept(1, NOW.minusSeconds(10));

        verify(states, never()).save(anyString(), any(), anyBoolean());
        assertThat(inserted).isEmpty();
    }

    @Test
    void invalidLocalTimingOrRecipientsStoresNothing() {
        processor.accept(new RefundRecordingObservationInfo(NOW, 3, 1, NOW.minusSeconds(10)), List.of(7L), NOW.plusSeconds(1), NOW, 0);
        assertThat(inserted).isEmpty();
        verify(states, never()).save(anyString(), any(), anyBoolean());

        assertThatThrownBy(() -> processor.accept(new RefundRecordingObservationInfo(NOW, 3, 0, null), List.of(), NOW, NOW, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
