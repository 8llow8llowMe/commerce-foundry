package com.commercefoundry.domainlayer.notification.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.notification.application.port.in.SettlementMismatchAlertUseCase;
import com.commercefoundry.domainlayer.settlementreconcile.domain.model.SettlementMismatchFoundEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SettlementMismatchNotificationListenerTest {

    private final SettlementMismatchAlertUseCase useCase = mock(SettlementMismatchAlertUseCase.class);
    private final SettlementMismatchNotificationListener listener = new SettlementMismatchNotificationListener(useCase);

    @Test
    @DisplayName("정산 대사 이벤트의 작업 아이디 · 건수를 자기 UseCase 에 넘긴다")
    void passesJobIdAndCountToUseCase() {
        listener.alert(new SettlementMismatchFoundEvent(42L, 3));

        verify(useCase).alert(42L, 3);
    }

    @Test
    @DisplayName("UseCase 가 던져도 작업을 실패시키지 않는다")
    void swallowsUseCaseFailure() {
        doThrow(new IllegalStateException("boom")).when(useCase).alert(42L, 3);

        assertThatCode(() -> listener.alert(new SettlementMismatchFoundEvent(42L, 3))).doesNotThrowAnyException();
    }
}
