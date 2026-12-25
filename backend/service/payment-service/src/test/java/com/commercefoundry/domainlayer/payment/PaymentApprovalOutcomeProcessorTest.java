package com.commercefoundry.domainlayer.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.application.port.out.PaymentApprovalOutcomePort;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentApprovalOutcomeProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes.CurrencyOutcome;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

class PaymentApprovalOutcomeProcessorTest {
    static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    static final Instant CUTOFF = Instant.parse("2026-11-02T00:00:00Z");
    final PaymentApprovalOutcomePort port = mock(PaymentApprovalOutcomePort.class);
    final PaymentApprovalOutcomeProcessor processor = new PaymentApprovalOutcomeProcessor(port);

    @Test
    void returnsPortRowsInOrder() {
        var krw = new CurrencyOutcome(CurrencyCode.KRW, 0, 3, null);
        var usd = new CurrencyOutcome(CurrencyCode.USD, 2, 0, FROM);
        when(port.countOutcomesByCurrency(FROM, CUTOFF)).thenReturn(List.of(krw, usd));
        assertThat(processor.countOutcomes(FROM, CUTOFF).currencies()).containsExactly(krw, usd);
    }

    @Test
    void sourceFailurePropagatesUnchanged() {
        var failure = new QueryTimeoutException("sentinel-private");
        when(port.countOutcomesByCurrency(FROM, CUTOFF)).thenThrow(failure);
        assertThatThrownBy(() -> processor.countOutcomes(FROM, CUTOFF)).isSameAs(failure);
    }

    @Test
    void rejectsCallerMistakesWithoutQuerying() {
        assertThatThrownBy(() -> processor.countOutcomes(CUTOFF, CUTOFF)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.countOutcomes(CUTOFF, FROM)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.countOutcomes(null, CUTOFF)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.countOutcomes(FROM, null)).isInstanceOf(IllegalArgumentException.class);
        verify(port, never()).countOutcomesByCurrency(any(), any());
    }
}
