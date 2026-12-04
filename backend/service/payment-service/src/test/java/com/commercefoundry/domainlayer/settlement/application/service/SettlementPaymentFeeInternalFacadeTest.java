package com.commercefoundry.domainlayer.settlement.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentLedgerProcessor;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementPaymentFeeInternalResponse;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.presenter.SettlementPaymentFeeInternalPresenter;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementPaymentFeeProcessor;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFee;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFeeStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.LinkedHashSet;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SettlementPaymentFeeInternalFacadeTest {

    final SettlementPaymentFeeProcessor feeProcessor = mock(SettlementPaymentFeeProcessor.class);
    final PaymentLedgerProcessor ledger = mock(PaymentLedgerProcessor.class);
    final SettlementPaymentFeeInternalFacade facade = new SettlementPaymentFeeInternalFacade(feeProcessor, ledger,
        new SettlementPaymentFeeInternalPresenter());

    @Test
    @DisplayName("정산 기능이 꺼져 있으면 결제 원장도 정산 표도 읽지 않고 settlementEnabled=false · 빈 목록이다")
    void disabledReadsNothing() {
        when(feeProcessor.settlementEnabled()).thenReturn(false);

        SettlementPaymentFeeInternalResponse response = facade.getPaymentFees(List.of(1L, 2L));

        assertThat(response.settlementEnabled()).isFalse();
        assertThat(response.items()).isEmpty();
        verifyNoInteractions(ledger);
        verify(feeProcessor, never()).assess(any(), anyList());
    }

    @Test
    @DisplayName("켜져 있으면 중복을 뺀 아이디로 원장을 읽고, 판정 결과를 문자열 아이디 · 부호 있는 금액 · 없으면 null 로 싣는다")
    void enabledReadsLedgerOnceAndPresentsFees() {
        List<Long> requested = List.of(2L, 1L, 2L);
        when(feeProcessor.settlementEnabled()).thenReturn(true);
        when(ledger.findByPaymentIds(any())).thenReturn(List.of());
        when(feeProcessor.assess(requested, List.of())).thenReturn(List.of(
            new SettlementPaymentFee(2L, SettlementPaymentFeeStatus.CONFIRMED, -120L, CurrencyCode.KRW),
            new SettlementPaymentFee(1L, SettlementPaymentFeeStatus.UNAVAILABLE, null, CurrencyCode.KRW)
        ));

        SettlementPaymentFeeInternalResponse response = facade.getPaymentFees(requested);

        verify(ledger).findByPaymentIds(new LinkedHashSet<>(List.of(2L, 1L)));
        assertThat(response.settlementEnabled()).isTrue();
        assertThat(response.items()).extracting(SettlementPaymentFeeInternalResponse.Item::paymentId).containsExactly("2", "1");
        assertThat(response.items().get(0).feeStatus().code()).isEqualTo("CONFIRMED");
        assertThat(response.items().get(0).feeAmount()).isEqualTo(MoneyItem.of(-120L, "KRW"));
        assertThat(response.items().get(1).feeStatus().code()).isEqualTo("UNAVAILABLE");
        assertThat(response.items().get(1).feeAmount()).isNull();
    }
}
