package com.commercefoundry.domainlayer.notification.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.application.info.PaymentRestorationObservationInfo;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OutboxAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentRestorationAlertPushPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import com.commercefoundry.global.properties.PaymentRestorationAlertProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Duration;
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

/** 결제 반영 재고 복원 이상 알림 판정 (#808) — 두 사고 · 해소 · 억제 · 잠금 순서 · 관측 거부 시 두 행 보존. */
class PaymentRestorationAlertStateProcessorTest {

    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00Z");
    private final OutboxAlertStatePort states = mock(OutboxAlertStatePort.class);
    private final NotificationRepositoryPort notifications = mock(NotificationRepositoryPort.class);
    private final PaymentRestorationAlertPushPort push = mock(PaymentRestorationAlertPushPort.class);
    private final List<Notification> inserted = new ArrayList<>();
    private final PaymentRestorationAlertStateProcessor processor = new PaymentRestorationAlertStateProcessor(states, notifications, push,
        new SnowflakeIdGenerator(1, 1), Clock.fixed(NOW, ZoneOffset.UTC),
        new PaymentRestorationAlertProperties(true, null, null, null, null, null, null), () -> 0L);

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

    private void accept(long pending, Instant oldestPending, long held, Instant oldestHeld) {
        processor.accept(new PaymentRestorationObservationInfo(NOW, pending, oldestPending, held, oldestHeld), List.of(7L, 8L), NOW, NOW, 0);
    }

    private static OutboxAlertState active(Instant observed) {
        return new OutboxAlertState(OutboxAlertState.Status.ACTIVE, observed, observed, observed, observed);
    }

    @Test
    void locksAgingBeforeHeldEveryTime() {
        accept(0, null, 0, null);

        var order = inOrder(states);
        order.verify(states).findLocked(OutboxAlertStatePort.RESTORE_AGING);
        order.verify(states).findLocked(OutboxAlertStatePort.RESTORE_HELD);
        order.verify(states).save(eq(OutboxAlertStatePort.RESTORE_AGING), any(), eq(true));
        order.verify(states).save(eq(OutboxAlertStatePort.RESTORE_HELD), any(), eq(true));
        assertThat(inserted).isEmpty(); // 사고 전의 0 은 알림이 없다
    }

    @Test
    void agingOverThresholdAndAnyHeldRaiseTwoCriticalIncidentsForEveryAdminAfterCommit() {
        accept(3, NOW.minus(Duration.ofMinutes(30)), 1, NOW.minusSeconds(1));

        assertThat(inserted).hasSize(4).allSatisfy(notification -> {
            assertThat(notification.kind()).isEqualTo(NotificationKind.ANOMALY);
            assertThat(notification.severity()).isEqualTo(NotificationSeverity.CRITICAL);
            assertThat(notification.linkPath()).isEqualTo("/admin/payments");
            assertThat(notification.sourceType()).isEqualTo("PAYMENT_RESTORATION_ALERT");
        });
        assertThat(inserted).extracting(Notification::title).containsExactly(
            "환불 대기 결제의 재고 정리가 30분 넘게 끝나지 않았습니다. 결제 화면에서 환불 대기 건을 확인해 주세요.",
            "환불 대기 결제의 재고 정리가 30분 넘게 끝나지 않았습니다. 결제 화면에서 환불 대기 건을 확인해 주세요.",
            PaymentRestorationAlertStateProcessor.HELD_STALLED, PaymentRestorationAlertStateProcessor.HELD_STALLED);
        verify(push, never()).enqueue(anyList());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(push).enqueue(inserted);
    }

    @Test
    void youngBacklogIsNotAnIncidentButHeldIsImmediate() {
        accept(5, NOW.minus(Duration.ofMinutes(29)), 1, NOW);

        assertThat(inserted).extracting(Notification::title).containsOnly(PaymentRestorationAlertStateProcessor.HELD_STALLED).hasSize(2);
    }

    @Test
    void freshZerosResolveActiveIncidentsOnceWithInfo() {
        Instant earlier = NOW.minusSeconds(60);
        when(states.findLocked(OutboxAlertStatePort.RESTORE_AGING)).thenReturn(Optional.of(active(earlier)));
        when(states.findLocked(OutboxAlertStatePort.RESTORE_HELD)).thenReturn(Optional.of(active(earlier)));

        accept(0, null, 0, null);

        assertThat(inserted).hasSize(4).allSatisfy(notification -> assertThat(notification.severity()).isEqualTo(NotificationSeverity.INFO));
        assertThat(inserted).extracting(Notification::title).containsExactly(PaymentRestorationAlertStateProcessor.AGING_RECOVERED,
            PaymentRestorationAlertStateProcessor.AGING_RECOVERED, PaymentRestorationAlertStateProcessor.HELD_RECOVERED,
            PaymentRestorationAlertStateProcessor.HELD_RECOVERED);
        verify(states).save(eq(OutboxAlertStatePort.RESTORE_AGING), any(), eq(false));
    }

    @Test
    void continuingIncidentIsSuppressedWithinOneHour() {
        Instant earlier = NOW.minusSeconds(60);
        when(states.findLocked(OutboxAlertStatePort.RESTORE_AGING)).thenReturn(Optional.of(active(earlier)));
        when(states.findLocked(OutboxAlertStatePort.RESTORE_HELD)).thenReturn(Optional.of(active(earlier)));

        accept(3, NOW.minus(Duration.ofHours(2)), 1, NOW.minusSeconds(120));

        assertThat(inserted).isEmpty();
        verify(states).save(eq(OutboxAlertStatePort.RESTORE_HELD), any(), eq(false)); // 워터마크는 전진한다
    }

    @Test
    void rejectionOfEitherRowPreservesBothRows() {
        // HELD 행만 더 최근 관측을 받아 둔 상태 — 이번 관측은 HELD 에서 거부되므로 AGING 도 저장하지 않는다
        when(states.findLocked(OutboxAlertStatePort.RESTORE_HELD))
            .thenReturn(Optional.of(new OutboxAlertState(OutboxAlertState.Status.NORMAL, NOW, NOW, null, null)));

        accept(3, NOW.minus(Duration.ofHours(1)), 0, null);

        verify(states, never()).save(anyString(), any(), anyBoolean());
        assertThat(inserted).isEmpty();
    }

    @Test
    void invalidLocalTimingOrRecipientsStoresNothing() {
        processor.accept(new PaymentRestorationObservationInfo(NOW, 1, NOW.minus(Duration.ofHours(1)), 0, null), List.of(7L), NOW.plusSeconds(1), NOW, 0);
        assertThat(inserted).isEmpty();
        verify(states, never()).save(anyString(), any(), anyBoolean());

        assertThatThrownBy(() -> processor.accept(new PaymentRestorationObservationInfo(NOW, 0, null, 0, null), List.of(), NOW, NOW, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
