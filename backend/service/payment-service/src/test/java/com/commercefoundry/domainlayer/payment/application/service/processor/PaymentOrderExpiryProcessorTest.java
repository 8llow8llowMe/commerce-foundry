package com.commercefoundry.domainlayer.payment.application.service.processor;

import static com.commercefoundry.domainlayer.payment.support.PaymentFixtures.ORDER_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.application.model.PaymentOrderExpiryOutcome;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentRepositoryPort;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAbortReason;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.domainlayer.payment.support.PaymentFixtures;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class PaymentOrderExpiryProcessorTest {

    private final PaymentRepositoryPort repository = mock(PaymentRepositoryPort.class);
    private final PaymentOrderExpiryProcessor processor = new PaymentOrderExpiryProcessor(repository);

    @Test
    @DisplayName("결제키 없는 READY 는 ABORTED(ORDER_EXPIRED)로 저장하고 활성 슬롯을 비운다")
    void abortsUnstartedReady() {
        when(repository.findActiveByOrderId(ORDER_ID)).thenReturn(Optional.of(PaymentFixtures.ready()));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(processor.abortUnstarted(ORDER_ID)).isEqualTo(PaymentOrderExpiryOutcome.ABORTED);

        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().status()).isEqualTo(PaymentStatus.ABORTED);
        assertThat(saved.getValue().abortReason()).isEqualTo(PaymentAbortReason.ORDER_EXPIRED);
        assertThat(saved.getValue().activeOrderId()).isNull();
        assertThat(saved.getValue().version()).isEqualTo(PaymentFixtures.ready().version());
    }

    @Test
    @DisplayName("활성 결제 시도가 없으면(준비 전 만료 · 이미 종결 · 같은 이벤트 재수신) 아무것도 저장하지 않는다")
    void noActivePaymentIsNoOp() {
        when(repository.findActiveByOrderId(ORDER_ID)).thenReturn(Optional.empty());

        assertThat(processor.abortUnstarted(ORDER_ID)).isEqualTo(PaymentOrderExpiryOutcome.NO_ACTIVE_PAYMENT);
        verify(repository, never()).save(any());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("approvalStarted")
    @DisplayName("결제키가 있는 시도는 PG 에서 승인됐을 수 있어 조회 없이 버리지 않는다 — 복구 스윕 · 회신 경로에 맡긴다")
    void leavesApprovalStartedAttempts(String name, Supplier<Payment> payment) {
        when(repository.findActiveByOrderId(ORDER_ID)).thenReturn(Optional.of(payment.get()));

        assertThat(processor.abortUnstarted(ORDER_ID)).isEqualTo(PaymentOrderExpiryOutcome.APPROVAL_STARTED);
        verify(repository, never()).save(any());
    }

    static Stream<Arguments> approvalStarted() {
        return Stream.of(
            Arguments.of("되돌린 READY(결제키 있음)", (Supplier<Payment>) PaymentFixtures::reverted),
            Arguments.of("IN_PROGRESS", (Supplier<Payment>) PaymentFixtures::inProgress),
            Arguments.of("UNKNOWN", (Supplier<Payment>) PaymentFixtures::unknown),
            Arguments.of("DONE", (Supplier<Payment>) PaymentFixtures::done)
        );
    }
}
