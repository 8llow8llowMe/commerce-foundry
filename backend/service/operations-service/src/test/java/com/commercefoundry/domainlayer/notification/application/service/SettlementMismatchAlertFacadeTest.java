package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.SettlementMismatchAlertProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 수신자 → 저장 → 푸시 순서와 단계별 실패 경계. 알림 실패가 호출자(정산 대사 작업)에게 번지지 않는다. 실제 커밋 · SSE 는 흐름 테스트의 몫이다. */
class SettlementMismatchAlertFacadeTest {

    private final SettlementMismatchAlertProcessor alerts = mock(SettlementMismatchAlertProcessor.class);
    private final PaymentAnomalyAlertPushProcessor push = mock(PaymentAnomalyAlertPushProcessor.class);
    private final SettlementMismatchAlertFacade facade = new SettlementMismatchAlertFacade(alerts, push);
    private final List<Notification> saved = List.of(Notification.create(1L,
        new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.WARNING, "정산 대사에서 맞지 않는 거래 3건이 새로 나왔습니다. 확인해 주세요.",
            "/admin/jobs/42", 7L, "SETTLEMENT_MISMATCH", 1L)));

    @BeforeEach
    void setUp() {
        when(alerts.recipients()).thenReturn(List.of(7L));
        when(alerts.record(42L, 3L, List.of(7L))).thenReturn(saved);
    }

    @Test
    @DisplayName("수신자를 읽고 저장한 뒤 저장된 알림을 푸시한다 — 순서대로")
    void readsRecipientsThenSavesThenPushes() {
        facade.alert(42L, 3L);

        var order = inOrder(alerts, push);
        order.verify(alerts).recipients();
        order.verify(alerts).record(42L, 3L, List.of(7L));
        order.verify(push).enqueue(saved);
    }

    @Test
    @DisplayName("수신자 조회가 실패하면 저장도 푸시도 하지 않고 던지지 않는다")
    void recipientFailureStopsQuietly() {
        when(alerts.recipients()).thenThrow(new IllegalStateException("auth down"));

        assertThatCode(() -> facade.alert(42L, 3L)).doesNotThrowAnyException();

        verify(alerts, never()).record(anyLong(), anyLong(), anyList());
        verifyNoInteractions(push);
    }

    @Test
    @DisplayName("저장이 실패하면 푸시하지 않고 던지지 않는다")
    void storageFailureSkipsPush() {
        when(alerts.record(42L, 3L, List.of(7L))).thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> facade.alert(42L, 3L)).doesNotThrowAnyException();

        verifyNoInteractions(push);
    }

    @Test
    @DisplayName("푸시가 실패해도 저장은 그대로이고 던지지 않는다")
    void pushFailureDoesNotPropagate() {
        doThrow(new IllegalStateException("sse down")).when(push).enqueue(any());

        assertThatCode(() -> facade.alert(42L, 3L)).doesNotThrowAnyException();

        verify(alerts).record(42L, 3L, List.of(7L));
    }
}
