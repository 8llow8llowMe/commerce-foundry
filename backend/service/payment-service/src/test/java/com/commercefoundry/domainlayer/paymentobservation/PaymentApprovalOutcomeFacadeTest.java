package com.commercefoundry.domainlayer.paymentobservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentApprovalOutcomeProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentApprovalOutcomeResponse;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.presenter.PaymentApprovalOutcomeInternalPresenter;
import com.commercefoundry.domainlayer.paymentobservation.application.exception.PaymentObservationException;
import com.commercefoundry.domainlayer.paymentobservation.application.service.PaymentApprovalOutcomeInternalFacade;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;

@ExtendWith(OutputCaptureExtension.class)
class PaymentApprovalOutcomeFacadeTest {
    static final Instant NOW = Instant.parse("2026-12-18T03:00:00.123456789Z");
    static final Instant CUTOFF = Instant.parse("2026-12-18T02:00:00.123456Z");
    static final Instant FROM = CUTOFF.minus(Duration.ofHours(1));
    final PaymentApprovalOutcomeProcessor processor = mock(PaymentApprovalOutcomeProcessor.class);
    final PaymentApprovalOutcomeInternalFacade facade =
        new PaymentApprovalOutcomeInternalFacade(processor, new PaymentApprovalOutcomeInternalPresenter(), Clock.fixed(NOW, ZoneOffset.UTC));

    static Stream<Arguments> invalidQueries() {
        return Stream.of(
            Arguments.of("시작 없음", null, CUTOFF),
            Arguments.of("컷오프 없음", FROM, null),
            Arguments.of("시작 = 컷오프", CUTOFF, CUTOFF),
            Arguments.of("시작 > 컷오프", CUTOFF, FROM),
            Arguments.of("컷오프가 현재 시각 뒤", FROM, NOW.truncatedTo(ChronoUnit.MICROS).plusNanos(1_000)),
            Arguments.of("24시간 + 1µs", CUTOFF.minus(Duration.ofHours(24)).minusNanos(1_000), CUTOFF),
            Arguments.of("시작이 1970 이전", Instant.EPOCH.minusNanos(1_000), Instant.EPOCH.plusSeconds(60)),
            Arguments.of("시작 나노초", FROM.plusNanos(1), CUTOFF),
            Arguments.of("컷오프 나노초", FROM, CUTOFF.minusNanos(1)));
    }

    static Stream<RuntimeException> failures() {
        return Stream.of(new QueryTimeoutException("sentinel-db-secret"), new CannotCreateTransactionException("sentinel-begin-secret"),
            new TransactionSystemException("sentinel-commit-secret"), new TransactionTimedOutException("sentinel-timeout-secret"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidQueries")
    void rejectsInvalidRangeWithPaymentObservation102WithoutQuerying(String name, Instant from, Instant cutoff) {
        Throwable result = catchThrowable(() -> facade.countApprovalOutcomes(from, cutoff));
        assertThat(result).isInstanceOf(PaymentObservationException.class).hasNoCause();
        assertThat(((PaymentObservationException) result).getErrorCode().getCode()).isEqualTo("PAYMENT_OBSERVATION_102");
        verify(processor, never()).countOutcomes(any(), any());
    }

    @Test
    void acceptsTheFullDayEndingNowAndTheEpochStart() {
        Instant now = NOW.truncatedTo(ChronoUnit.MICROS);
        var empty = new PaymentApprovalOutcomes(List.of());
        when(processor.countOutcomes(now.minus(Duration.ofHours(24)), now)).thenReturn(empty);
        when(processor.countOutcomes(Instant.EPOCH, Instant.EPOCH.plusNanos(1_000))).thenReturn(empty);

        assertThat(facade.countApprovalOutcomes(now.minus(Duration.ofHours(24)), now)).isEqualTo(new PaymentApprovalOutcomeResponse(List.of()));
        assertThat(facade.countApprovalOutcomes(Instant.EPOCH, Instant.EPOCH.plusNanos(1_000)).currencies()).isEmpty();
    }

    @Test
    void mapsEveryCurrencyInOrderAndKeepsNullFailureTime() {
        when(processor.countOutcomes(FROM, CUTOFF)).thenReturn(new PaymentApprovalOutcomes(List.of(
            new PaymentApprovalOutcomes.CurrencyOutcome(CurrencyCode.KRW, 0, 12, null),
            new PaymentApprovalOutcomes.CurrencyOutcome(CurrencyCode.USD, 3, 1, FROM.plusNanos(1_000)))));

        assertThat(facade.countApprovalOutcomes(FROM, CUTOFF).currencies()).containsExactly(
            new PaymentApprovalOutcomeResponse.CurrencyOutcome("KRW", 0, 12, null),
            new PaymentApprovalOutcomeResponse.CurrencyOutcome("USD", 3, 1, FROM.plusNanos(1_000)));
    }

    @ParameterizedTest
    @MethodSource("failures")
    void translatesQueryAndTransactionFailuresToFixed503WithoutCause(RuntimeException failure, CapturedOutput output) {
        when(processor.countOutcomes(FROM, CUTOFF)).thenThrow(failure);

        Throwable result = catchThrowable(() -> facade.countApprovalOutcomes(FROM, CUTOFF));

        assertThat(result).isInstanceOf(PaymentObservationException.class).hasNoCause();
        assertThat(result.getMessage()).doesNotContain("sentinel");
        assertThat(((PaymentObservationException) result).getErrorCode().getCode()).isEqualTo("PAYMENT_OBSERVATION_001");
        assertThat(output.getAll()).contains("PAYMENT_OBSERVATION_001", failure.getClass().getSimpleName())
            .doesNotContain("sentinel", FROM.toString(), CUTOFF.toString());
    }
}
