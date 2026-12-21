package com.commercefoundry.domainlayer.paymentobservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentUnknownCandidateProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentUnknownCandidateResponse;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.presenter.PaymentUnknownCandidateInternalPresenter;
import com.commercefoundry.domainlayer.paymentobservation.application.exception.PaymentObservationException;
import com.commercefoundry.domainlayer.paymentobservation.application.info.PaymentUnknownCandidateInfo;
import com.commercefoundry.domainlayer.paymentobservation.application.service.PaymentUnknownCandidateInternalFacade;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;

@ExtendWith(OutputCaptureExtension.class)
class PaymentUnknownCandidateFacadeTest {
    static final Instant NOW = Instant.parse("2026-12-18T03:00:00.123456789Z");
    static final Instant CUTOFF = Instant.parse("2026-12-18T02:00:00.123456Z");
    static final Instant FROM = CUTOFF.minus(Duration.ofDays(90));
    final PaymentUnknownCandidateProcessor processor = mock(PaymentUnknownCandidateProcessor.class);
    final PaymentUnknownCandidateInternalFacade facade =
        new PaymentUnknownCandidateInternalFacade(processor, new PaymentUnknownCandidateInternalPresenter(), Clock.fixed(NOW, ZoneOffset.UTC));

    static Stream<Arguments> invalidQueries() {
        Instant now = NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return Stream.of(
            Arguments.of("시작 = 컷오프", CUTOFF, CUTOFF, 10),
            Arguments.of("시작 > 컷오프", CUTOFF, FROM, 10),
            Arguments.of("컷오프가 현재 시각 뒤", FROM, now.plusNanos(1_000), 10),
            Arguments.of("366일 + 1µs", CUTOFF.minus(Duration.ofDays(366)).minusNanos(1_000), CUTOFF, 10),
            Arguments.of("시작이 1970 이전", Instant.EPOCH.minusNanos(1_000), Instant.EPOCH.plusSeconds(60), 10),
            Arguments.of("시작 나노초", FROM.plusNanos(1), CUTOFF, 10),
            Arguments.of("컷오프 나노초", FROM, CUTOFF.minusNanos(1), 10),
            Arguments.of("상한 0", FROM, CUTOFF, 0),
            Arguments.of("상한 음수", FROM, CUTOFF, -1),
            Arguments.of("상한 51", FROM, CUTOFF, 51));
    }

    static Stream<RuntimeException> failures() {
        return Stream.of(new QueryTimeoutException("sentinel-db-secret"), new CannotCreateTransactionException("sentinel-begin-secret"),
            new TransactionSystemException("sentinel-commit-secret"), new TransactionTimedOutException("sentinel-timeout-secret"),
            new DataIntegrityViolationException("sentinel-missing-reason"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidQueries")
    void rejectsInvalidRangeWithPaymentObservation101WithoutQuerying(String name, Instant from, Instant cutoff, int limit) {
        Throwable result = catchThrowable(() -> facade.findUnknownCandidates(from, cutoff, limit, null, null, false));
        assertThat(result).isInstanceOf(PaymentObservationException.class).hasNoCause();
        assertThat(((PaymentObservationException) result).getErrorCode().getCode()).isEqualTo("PAYMENT_OBSERVATION_101");
        verify(processor, never()).findUnknownCandidates(any(), any(), anyInt(), any());
    }

    @Test
    void acceptsBoundariesAndPassesQueryUnchanged() {
        Instant now = NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Instant from = now.minus(Duration.ofDays(366));
        when(processor.findUnknownCandidates(from, now, 50, null)).thenReturn(new PaymentUnknownCandidates(List.of(), false));
        assertThat(facade.findUnknownCandidates(from, now, 50, null, null, false)).isEqualTo(new PaymentUnknownCandidateResponse(List.of(), false));
        when(processor.findUnknownCandidates(FROM, CUTOFF, 1, null)).thenReturn(new PaymentUnknownCandidates(List.of(), true));
        assertThat(facade.findUnknownCandidates(FROM, CUTOFF, 1, null, null, false).truncated()).isTrue();
    }

    @Test
    void mapsIdentifierToStringAndKeepsOrderAndTruncation() {
        var candidates = List.of(
            new PaymentUnknownCandidates.Candidate(9_200_000_000_000_000_001L, FROM, PaymentUnknownReason.MANUAL_REVIEW),
            new PaymentUnknownCandidates.Candidate(42L, FROM.plusNanos(1_000), PaymentUnknownReason.TIMEOUT));
        when(processor.findUnknownCandidates(FROM, CUTOFF, 2, null)).thenReturn(new PaymentUnknownCandidates(candidates, true));

        var response = facade.findUnknownCandidates(FROM, CUTOFF, 2, null, null, false);

        assertThat(response.truncated()).isTrue();
        assertThat(response.candidates()).containsExactly(
            new PaymentUnknownCandidateResponse.Candidate("9200000000000000001", FROM, "MANUAL_REVIEW"),
            new PaymentUnknownCandidateResponse.Candidate("42", FROM.plusNanos(1_000), "TIMEOUT"));
    }

    @ParameterizedTest
    @EnumSource(PaymentUnknownReason.class)
    void everyPaymentReasonMapsToFixedCodeOfSameName(PaymentUnknownReason reason) {
        when(processor.findUnknownCandidates(FROM, CUTOFF, 1, null))
            .thenReturn(new PaymentUnknownCandidates(List.of(new PaymentUnknownCandidates.Candidate(1L, FROM, reason)), false));
        assertThat(facade.findUnknownCandidates(FROM, CUTOFF, 1, null, null, false).candidates().getFirst().unknownReason()).isEqualTo(reason.name());
    }

    @Test
    void fixedCodeListEqualsPaymentReasonList() {
        assertThat(Arrays.stream(PaymentUnknownCandidateInfo.Reason.values()).map(Enum::name))
            .containsExactlyElementsOf(Arrays.stream(PaymentUnknownReason.values()).map(Enum::name).toList());
    }

    @ParameterizedTest
    @MethodSource("failures")
    void translatesQueryAndTransactionFailuresToFixed503WithoutCause(RuntimeException failure, CapturedOutput output) {
        when(processor.findUnknownCandidates(FROM, CUTOFF, 10, null)).thenThrow(failure);

        Throwable result = catchThrowable(() -> facade.findUnknownCandidates(FROM, CUTOFF, 10, null, null, false));

        assertThat(result).isInstanceOf(PaymentObservationException.class).hasNoCause();
        assertThat(result.getMessage()).doesNotContain("sentinel");
        assertThat(((PaymentObservationException) result).getErrorCode().getCode()).isEqualTo("PAYMENT_OBSERVATION_001");
        assertThat(output.getAll()).contains("PAYMENT_OBSERVATION_001", failure.getClass().getSimpleName()).doesNotContain("sentinel");
    }
}
