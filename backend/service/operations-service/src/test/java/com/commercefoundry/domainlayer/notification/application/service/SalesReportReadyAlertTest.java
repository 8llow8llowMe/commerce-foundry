package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

import com.commercefoundry.domainlayer.notification.adapter.in.event.SalesReportReadyNotificationListener;
import com.commercefoundry.domainlayer.notification.application.port.in.SalesReportReadyAlertUseCase;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.SalesReportReadyAlertProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportGeneratedEvent;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 정기 매출 리포트 준비 알림 (#220 PR3b) — 리스너는 정기 생성분만 넘기고, Facade 는 수신자 → 저장 → 푸시 순서와 실패 경계를, Processor 는 알림 모양을 정한다.
 * 운영자가 요청한 리포트는 작업 완료 알림만 가야 해서 여기서는 아무것도 하지 않는다.
 */
class SalesReportReadyAlertTest {

    private static final LocalDate START = LocalDate.of(2026, 11, 23);
    private static final LocalDate END = LocalDate.of(2026, 11, 29);
    private static final SalesReportPeriod WEEK = new SalesReportPeriod(SalesReportPeriod.Type.WEEKLY, START, END);

    @Nested
    @DisplayName("리스너")
    class Listener {

        private final SalesReportReadyAlertUseCase useCase = mock(SalesReportReadyAlertUseCase.class);
        private final SalesReportReadyNotificationListener listener = new SalesReportReadyNotificationListener(useCase);

        @Test
        @DisplayName("정기 생성 리포트는 기간 단위 이름 · 날짜와 함께 알림 유스케이스로 넘긴다")
        void scheduledReportIsAlerted() {
            listener.alert(new SalesReportGeneratedEvent(901L, 42L, WEEK, SalesReport.Source.SCHEDULED));

            verify(useCase).alert(901L, "주간", START, END);
        }

        @Test
        @DisplayName("운영자 요청 리포트는 알리지 않는다 — 요청자에게 작업 완료 알림이 이미 간다")
        void requestedReportIsNotFannedOut() {
            listener.alert(new SalesReportGeneratedEvent(901L, 42L, WEEK, SalesReport.Source.REQUESTED));

            verifyNoInteractions(useCase);
        }

        @Test
        @DisplayName("알림이 실패해도 리포트 작업으로 번지지 않는다")
        void failureDoesNotPropagate() {
            doThrow(new IllegalStateException("down")).when(useCase).alert(anyLong(), any(), any(), any());

            assertThatCode(() -> listener.alert(new SalesReportGeneratedEvent(901L, 42L, WEEK, SalesReport.Source.SCHEDULED))).doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("Facade")
    class Facade {

        private final SalesReportReadyAlertProcessor alerts = mock(SalesReportReadyAlertProcessor.class);
        private final PaymentAnomalyAlertPushProcessor push = mock(PaymentAnomalyAlertPushProcessor.class);
        private final SalesReportReadyAlertFacade facade = new SalesReportReadyAlertFacade(alerts, push);

        @Test
        @DisplayName("수신자를 읽고 저장한 뒤 저장된 알림을 푸시한다 — 순서대로")
        void readsRecipientsThenSavesThenPushes() {
            List<Notification> saved = List.of();
            when(alerts.recipients()).thenReturn(List.of(7L, 8L));
            when(alerts.record(901L, "주간", START, END, List.of(7L, 8L))).thenReturn(saved);

            facade.alert(901L, "주간", START, END);

            var order = inOrder(alerts, push);
            order.verify(alerts).recipients();
            order.verify(alerts).record(901L, "주간", START, END, List.of(7L, 8L));
            order.verify(push).enqueue(saved);
        }

        @Test
        @DisplayName("수신자 조회가 실패하면 저장도 푸시도 하지 않고 던지지 않는다")
        void recipientFailureStopsQuietly() {
            when(alerts.recipients()).thenThrow(new IllegalStateException("auth down"));

            assertThatCode(() -> facade.alert(901L, "주간", START, END)).doesNotThrowAnyException();

            verify(alerts, never()).record(anyLong(), any(), any(), any(), anyList());
            verifyNoInteractions(push);
        }
    }

    @Nested
    @DisplayName("Processor")
    class Processor {

        private final NotificationRecipientPort recipientPort = mock(NotificationRecipientPort.class);
        private final NotificationBatchInsertPort batchInsertPort = mock(NotificationBatchInsertPort.class);
        private final SalesReportReadyAlertProcessor processor =
            new SalesReportReadyAlertProcessor(recipientPort, batchInsertPort, new SnowflakeIdGenerator(0, 1));

        @Test
        @DisplayName("수신자마다 리포트 준비 알림 한 건 — 안내 · 리포트 상세 링크 · 기간만 담은 제목")
        void createsOneInfoPerRecipient() {
            when(batchInsertPort.insertAll(anyList())).thenAnswer(invocation -> invocation.getArgument(0));

            List<Notification> saved = processor.record(901L, "주간", START, END, List.of(7L, 8L));

            assertThat(saved).extracting(Notification::recipientMemberId).containsExactly(7L, 8L);
            assertThat(saved).allSatisfy(notification -> {
                assertThat(notification.kind()).isEqualTo(NotificationKind.REPORT_READY);
                assertThat(notification.severity()).isEqualTo(NotificationSeverity.INFO);
                assertThat(notification.title()).isEqualTo("주간 매출 리포트가 준비되었습니다 (2026-11-23 ~ 2026-11-29)");
                assertThat(notification.linkPath()).isEqualTo("/admin/reports/sales/901");
                assertThat(notification.sourceType()).isEqualTo("SALES_REPORT");
                assertThat(notification.sourceId()).isEqualTo(notification.id());
            });
            assertThat(processor.record(902L, "일간", END, END, List.of(7L)).get(0).title()).isEqualTo("일간 매출 리포트가 준비되었습니다 (2026-11-29)");
        }

        @Test
        @DisplayName("잘못된 리포트 아이디 · 수신자는 저장하지 않고 거절한다")
        void rejectsInvalidInput() {
            assertThatThrownBy(() -> processor.record(0, "주간", START, END, List.of(7L))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> processor.record(901L, "주간", START, END, List.of())).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> processor.record(901L, "주간", START, END, List.of(7L, 7L))).isInstanceOf(IllegalArgumentException.class);
            verify(batchInsertPort, never()).insertAll(anyList());
        }
    }
}
