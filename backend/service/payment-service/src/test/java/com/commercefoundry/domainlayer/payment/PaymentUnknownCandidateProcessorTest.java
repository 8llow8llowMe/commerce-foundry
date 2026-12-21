package com.commercefoundry.domainlayer.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.PaymentUnknownCandidateAdapter;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.PaymentUnknownCandidateRepository;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentUnknownCandidatePort;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentUnknownCandidateProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates.Candidate;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.domain.Limit;

class PaymentUnknownCandidateProcessorTest {
    static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    static final Instant CUTOFF = Instant.parse("2026-11-02T00:00:00Z");
    final PaymentUnknownCandidatePort port = mock(PaymentUnknownCandidatePort.class);
    final PaymentUnknownCandidateProcessor processor = new PaymentUnknownCandidateProcessor(port);

    @Test
    void readsOneExtraRowOnlyToDecideTruncation() {
        when(port.findUnknownCandidates(FROM, CUTOFF, 3, null)).thenReturn(List.of(candidate(1), candidate(2), candidate(3)));
        var truncated = processor.findUnknownCandidates(FROM, CUTOFF, 2, null);
        assertThat(truncated.truncated()).isTrue();
        assertThat(truncated.candidates()).containsExactly(candidate(1), candidate(2));

        when(port.findUnknownCandidates(FROM, CUTOFF, 4, null)).thenReturn(List.of(candidate(1), candidate(2), candidate(3)));
        var exact = processor.findUnknownCandidates(FROM, CUTOFF, 3, null);
        assertThat(exact.truncated()).isFalse();
        assertThat(exact.candidates()).containsExactly(candidate(1), candidate(2), candidate(3));
    }

    @Test
    void sourceFailurePropagatesUnchanged() {
        var failure = new QueryTimeoutException("sentinel-private");
        when(port.findUnknownCandidates(FROM, CUTOFF, 2, null)).thenThrow(failure);
        assertThatThrownBy(() -> processor.findUnknownCandidates(FROM, CUTOFF, 1, null)).isSameAs(failure);
    }

    @Test
    void rejectsCallerMistakesWithoutQuerying() {
        assertThatThrownBy(() -> processor.findUnknownCandidates(CUTOFF, CUTOFF, 1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.findUnknownCandidates(CUTOFF, FROM, 1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.findUnknownCandidates(null, CUTOFF, 1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.findUnknownCandidates(FROM, CUTOFF, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.findUnknownCandidates(FROM, CUTOFF, Integer.MAX_VALUE, null)).isInstanceOf(IllegalArgumentException.class);
        verify(port, never()).findUnknownCandidates(any(), any(), anyInt(), any());
    }

    @Test
    void adapterFailsWholeReadInsteadOfInventingReasonForRowWithoutReason() {
        var repository = mock(PaymentUnknownCandidateRepository.class);
        var valid = row(9_200_000_000_000_000_001L, FROM, PaymentUnknownReason.MANUAL_REVIEW);
        var missingReason = row(9_200_000_000_000_000_002L, FROM, null);
        when(repository.findUnknownCandidates(FROM, CUTOFF, Limit.of(3))).thenReturn(List.of(valid, missingReason));
        var adapter = new PaymentUnknownCandidateAdapter(repository);

        assertThatThrownBy(() -> adapter.findUnknownCandidates(FROM, CUTOFF, 3, null))
            .isInstanceOf(DataIntegrityViolationException.class).hasNoCause()
            .message().doesNotContain("9200000000000000002");

        when(repository.findUnknownCandidates(FROM, CUTOFF, Limit.of(3))).thenReturn(List.of(valid));
        assertThat(adapter.findUnknownCandidates(FROM, CUTOFF, 3, null))
            .containsExactly(new Candidate(9_200_000_000_000_000_001L, FROM, PaymentUnknownReason.MANUAL_REVIEW));
    }

    private static Candidate candidate(long id) {
        return new Candidate(id, FROM.plusSeconds(id), PaymentUnknownReason.TIMEOUT);
    }

    private static PaymentUnknownCandidateRepository.Row row(long id, Instant approvalStartedAt, PaymentUnknownReason reason) {
        var row = mock(PaymentUnknownCandidateRepository.Row.class);
        when(row.getPaymentId()).thenReturn(id);
        when(row.getApprovalStartedAt()).thenReturn(approvalStartedAt);
        when(row.getUnknownReason()).thenReturn(reason);
        return row;
    }
}
