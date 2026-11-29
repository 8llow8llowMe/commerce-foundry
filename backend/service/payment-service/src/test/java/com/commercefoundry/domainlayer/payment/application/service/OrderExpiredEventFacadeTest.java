package com.commercefoundry.domainlayer.payment.application.service;

import static com.commercefoundry.domainlayer.payment.support.PaymentFixtures.ORDER_ID;
import static com.commercefoundry.domainlayer.payment.support.PaymentFixtures.PAYMENT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.application.command.OrderExpiredCommand;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentPersistenceConflictException;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentPersistenceConflictException.Kind;
import com.commercefoundry.domainlayer.payment.application.model.PaymentOrderExpiryOutcome;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentOrderExpiryProcessor;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderExpiredEventFacadeTest {

    private final PaymentOrderExpiryProcessor processor = mock(PaymentOrderExpiryProcessor.class);
    private final OrderExpiredEventFacade facade = new OrderExpiredEventFacade(processor);
    private final OrderExpiredCommand command = new OrderExpiredCommand(UUID.randomUUID(), ORDER_ID);

    @Test
    @DisplayName("결제키 없는 READY 를 버린 결과를 그대로 돌려준다")
    void delegates() {
        when(processor.abortUnstarted(ORDER_ID)).thenReturn(PaymentOrderExpiryOutcome.ABORTED);

        assertThat(facade.handle(command)).isEqualTo(PaymentOrderExpiryOutcome.ABORTED);
    }

    @Test
    @DisplayName("동시 승인 시작이 먼저 커밋해 버전 충돌이면 새 트랜잭션에서 다시 읽는다 — 결제키가 생겼으니 버리지 않는다")
    void versionConflictWithApprovalStartRereads() {
        when(processor.abortUnstarted(ORDER_ID))
            .thenThrow(new PaymentPersistenceConflictException(Kind.VERSION, PAYMENT_ID, ORDER_ID))
            .thenReturn(PaymentOrderExpiryOutcome.APPROVAL_STARTED);

        assertThat(facade.handle(command)).isEqualTo(PaymentOrderExpiryOutcome.APPROVAL_STARTED);
        verify(processor, times(2)).abortUnstarted(ORDER_ID);
    }

    @Test
    @DisplayName("재준비(새 READY)가 먼저 커밋해 버전 충돌이면 다시 읽은 새 READY 를 버린다 — 만료된 주문이라 그 시도도 결제할 수 없다")
    void versionConflictWithReprepareAbortsNewReady() {
        when(processor.abortUnstarted(ORDER_ID))
            .thenThrow(new PaymentPersistenceConflictException(Kind.VERSION, PAYMENT_ID, ORDER_ID))
            .thenReturn(PaymentOrderExpiryOutcome.ABORTED);

        assertThat(facade.handle(command)).isEqualTo(PaymentOrderExpiryOutcome.ABORTED);
        verify(processor, times(2)).abortUnstarted(ORDER_ID);
    }

    @Test
    @DisplayName("다시 읽어도 충돌하면 올린다 — 컨슈머 재시도가 새로 읽는다")
    void secondConflictPropagates() {
        PaymentPersistenceConflictException conflict = new PaymentPersistenceConflictException(Kind.VERSION, PAYMENT_ID, ORDER_ID);
        when(processor.abortUnstarted(ORDER_ID)).thenThrow(conflict);

        assertThatThrownBy(() -> facade.handle(command)).isSameAs(conflict);
        verify(processor, times(2)).abortUnstarted(ORDER_ID);
    }

    @Test
    @DisplayName("버전 밖의 충돌은 다시 읽지 않고 올린다")
    void otherConflictPropagatesImmediately() {
        PaymentPersistenceConflictException conflict = new PaymentPersistenceConflictException(Kind.ACTIVE_SLOT, PAYMENT_ID, ORDER_ID);
        when(processor.abortUnstarted(ORDER_ID)).thenThrow(conflict);

        assertThatThrownBy(() -> facade.handle(command)).isSameAs(conflict);
        verify(processor, times(1)).abortUnstarted(ORDER_ID);
    }
}
