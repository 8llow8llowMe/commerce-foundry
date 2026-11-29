package com.commercefoundry.domainlayer.notification.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 수신자마다 알림 한 건을 만드는 규칙 · 건수만 담는 제목 · 입력 거절. 실제 저장은 포트 스텁이다. */
class SettlementMismatchAlertProcessorTest {

    private final NotificationRecipientPort recipientPort = mock(NotificationRecipientPort.class);
    private final NotificationBatchInsertPort batchInsertPort = mock(NotificationBatchInsertPort.class);
    private final SettlementMismatchAlertProcessor processor =
        new SettlementMismatchAlertProcessor(recipientPort, batchInsertPort, new SnowflakeIdGenerator(0, 1));

    @BeforeEach
    void setUp() {
        when(batchInsertPort.insertAll(anyList())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    @DisplayName("수신자마다 알림 한 건 — 이상 탐지 · 주의 · 작업 상세 링크 · 건수만 담은 제목, 출처 아이디는 알림 아이디라 수신자끼리 겹치지 않는다")
    void createsOneWarningPerRecipient() {
        List<Notification> saved = processor.record(42L, 3, List.of(7L, 8L, 9L));

        assertThat(saved).hasSize(3);
        assertThat(saved).extracting(Notification::recipientMemberId).containsExactly(7L, 8L, 9L);
        assertThat(saved).allSatisfy(notification -> {
            assertThat(notification.kind()).isEqualTo(NotificationKind.ANOMALY);
            assertThat(notification.severity()).isEqualTo(NotificationSeverity.WARNING);
            assertThat(notification.title()).isEqualTo("정산 대사에서 맞지 않는 거래 3건이 새로 나왔습니다. 확인해 주세요.");
            assertThat(notification.linkPath()).isEqualTo("/admin/jobs/42");
            assertThat(notification.sourceType()).isEqualTo("SETTLEMENT_MISMATCH");
            assertThat(notification.sourceId()).isEqualTo(notification.id());
            assertThat(notification.unread()).isTrue();
        });
        assertThat(saved).extracting(Notification::id).doesNotHaveDuplicates();
        assertThat(saved).extracting(Notification::sourceId).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("제목은 건수만 천 단위 구분으로 싣는다")
    void titleCarriesOnlyTheCount() {
        assertThat(SettlementMismatchAlertProcessor.title(1)).isEqualTo("정산 대사에서 맞지 않는 거래 1건이 새로 나왔습니다. 확인해 주세요.");
        assertThat(SettlementMismatchAlertProcessor.title(1234)).isEqualTo("정산 대사에서 맞지 않는 거래 1,234건이 새로 나왔습니다. 확인해 주세요.");
    }

    @Test
    @DisplayName("수신자 조회는 수신자 포트에 맡긴다")
    void recipientsDelegateToPort() {
        when(recipientPort.findAllActiveAdminIds()).thenReturn(List.of(7L));

        assertThat(processor.recipients()).containsExactly(7L);
    }

    @Test
    @DisplayName("잘못된 작업 아이디 · 건수 · 수신자는 저장하지 않고 거절한다")
    void rejectsInvalidInput() {
        List<Long> withNull = new ArrayList<>(Arrays.asList(7L, null));
        List<Long> tooMany = LongStream.rangeClosed(1, 1001).boxed().toList();

        assertThatThrownBy(() -> processor.record(0, 3, List.of(7L))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.record(42L, 0, List.of(7L))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.record(42L, 3, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.record(42L, 3, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.record(42L, 3, List.of(7L, 7L))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.record(42L, 3, List.of(0L))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.record(42L, 3, withNull)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.record(42L, 3, tooMany)).isInstanceOf(IllegalArgumentException.class);
        verify(batchInsertPort, never()).insertAll(anyList());
    }

    @Test
    @DisplayName("저장은 한 번의 일괄 저장이다")
    void savesInOneBatch() {
        processor.record(42L, 3, List.of(7L, 8L));

        verify(batchInsertPort, times(1)).insertAll(argThat(batch -> batch.size() == 2));
        verifyNoInteractions(recipientPort);
    }
}
