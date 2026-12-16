package com.commercefoundry.domainlayer.aiusage.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import com.commercefoundry.domainlayer.aiusage.application.info.SupportFaqDailyFailureInfo;
import com.commercefoundry.domainlayer.aiusage.application.port.out.SupportFaqFailureObservationPort;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqDailyFailureObservation;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqFailureObservation;
import com.commercefoundry.global.properties.AiUsageProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

@ExtendWith(OutputCaptureExtension.class)
class SupportFaqFailureObservationProcessorTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate DECEMBER_1 = LocalDate.of(2026, 12, 1);
    private static final LocalDate DECEMBER_3 = DECEMBER_1.plusDays(2);
    private static final Instant DECEMBER_1_START = Instant.parse("2026-11-30T15:00:00Z");
    private static final Instant DECEMBER_3_START = Instant.parse("2026-12-02T15:00:00Z");
    private static final SupportFaqFailureObservation EMPTY = new SupportFaqFailureObservation(0, 0, 0, 0, 0, 0, 0);

    private final SupportFaqFailureObservationPort port = mock(SupportFaqFailureObservationPort.class);
    private final SupportFaqFailureObservationProcessor processor = new SupportFaqFailureObservationProcessor(port, properties());

    static Stream<Arguments> invalidWindows() {
        Instant end = DECEMBER_3_START;
        return Stream.of(
            Arguments.of(null, DECEMBER_3, end),
            Arguments.of(DECEMBER_1, null, end),
            Arguments.of(DECEMBER_1, DECEMBER_3, null),
            Arguments.of(DECEMBER_1, DECEMBER_1, end),
            Arguments.of(DECEMBER_3, DECEMBER_1, end),
            Arguments.of(DECEMBER_1, DECEMBER_1.plusDays(32), DECEMBER_1_START.plus(Duration.ofDays(32))),
            Arguments.of(LocalDate.of(0, 12, 31), LocalDate.of(1, 1, 1), end),
            Arguments.of(LocalDate.of(9999, 12, 31), LocalDate.of(10000, 1, 1), end),
            Arguments.of(DECEMBER_1, DECEMBER_3, end.minusNanos(1)),
            Arguments.of(DECEMBER_1, DECEMBER_3, Instant.parse("9999-12-31T23:59:59.999999001Z")));
    }

    @ParameterizedTest
    @MethodSource("invalidWindows")
    void dailyReadRejectsExactlyTheWindowsThePeriodReadRejectsWithoutTouchingTheLedger(LocalDate from, LocalDate to, Instant asOf) {
        assertInvalid(() -> processor.read(from, to, asOf));
        assertInvalid(() -> processor.readDaily(from, to, asOf));
        verifyNoInteractions(port);
    }

    @Test
    void dailyReadPassesTheRequestedCallDaysAndCutoffThrough() {
        var days = List.of(
            new SupportFaqDailyFailureObservation(DECEMBER_1, new SupportFaqFailureObservation(1, 0, 1, 0, 0, 0, 0)),
            new SupportFaqDailyFailureObservation(DECEMBER_1.plusDays(1), EMPTY));
        when(port.readSupportFaqDailyFailures(DECEMBER_1, DECEMBER_3, DECEMBER_3_START)).thenReturn(days);
        when(port.readSupportFaqFailures(DECEMBER_1_START, DECEMBER_3_START, DECEMBER_3_START)).thenReturn(EMPTY);

        assertThat(processor.readDaily(DECEMBER_1, DECEMBER_3, DECEMBER_3_START)).isEqualTo(days);
        assertThat(processor.read(DECEMBER_1, DECEMBER_3, DECEMBER_3_START)).isEqualTo(EMPTY);
        assertThat(processor.readDailyWindow(DECEMBER_1, DECEMBER_3, DECEMBER_3_START))
            .isEqualTo(new SupportFaqDailyFailureInfo(DECEMBER_1, DECEMBER_3, SEOUL, DECEMBER_3_START, days));
    }

    @ParameterizedTest
    @MethodSource("invalidWindows")
    void dailyWindowReadRejectsTheSameWindowsWithoutTouchingTheLedger(LocalDate from, LocalDate to, Instant asOf) {
        assertInvalid(() -> processor.readDailyWindow(from, to, asOf));
        verifyNoInteractions(port);
    }

    @Test
    void dailyReadTranslatesLedgerFailuresLikeThePeriodReadWithoutTheCauseMessage(CapturedOutput output) {
        when(port.readSupportFaqDailyFailures(DECEMBER_1, DECEMBER_3, DECEMBER_3_START))
            .thenThrow(new DataAccessResourceFailureException("synthetic-row-detail"))
            .thenThrow(new CannotCreateTransactionException("synthetic-transaction-detail"));
        when(port.readSupportFaqFailures(DECEMBER_1_START, DECEMBER_3_START, DECEMBER_3_START))
            .thenThrow(new DataAccessResourceFailureException("synthetic-row-detail"));

        assertUnavailable(() -> processor.readDaily(DECEMBER_1, DECEMBER_3, DECEMBER_3_START));
        assertUnavailable(() -> processor.readDaily(DECEMBER_1, DECEMBER_3, DECEMBER_3_START));
        assertUnavailable(() -> processor.read(DECEMBER_1, DECEMBER_3, DECEMBER_3_START));

        assertThat(output.getOut())
            .contains("Support FAQ failure observation failed. causeType=DataAccessResourceFailureException")
            .contains("Support FAQ failure observation failed. causeType=CannotCreateTransactionException")
            .doesNotContain("synthetic-row-detail", "synthetic-transaction-detail");
    }

    private static void assertInvalid(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AiUsageException.class, errorCode(AiUsageErrorCode.INVALID_DAILY_WINDOW));
    }

    private static void assertUnavailable(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AiUsageException.class, errorCode(AiUsageErrorCode.LEDGER_UNAVAILABLE));
    }

    private static Consumer<AiUsageException> errorCode(AiUsageErrorCode expected) {
        return exception -> assertThat(exception.getErrorCode()).isEqualTo(expected);
    }

    private static AiUsageProperties properties() {
        AiUsageProperties properties = mock(AiUsageProperties.class);
        when(properties.budget()).thenReturn(new AiUsageProperties.Budget(null, SEOUL, "0.8", List.of()));
        return properties;
    }
}
