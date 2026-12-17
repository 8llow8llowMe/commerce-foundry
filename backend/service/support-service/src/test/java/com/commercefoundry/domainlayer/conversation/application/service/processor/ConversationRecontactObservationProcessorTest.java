package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor.RecontactCandidate;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact.Status;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ConversationRecontactObservationProcessorTest {
    private static final Instant DAY_START = Instant.parse("2026-12-09T15:00:00Z");
    private static final Instant DAY_END = DAY_START.plus(Duration.ofDays(1));
    private static final Instant AS_OF = Instant.parse("2026-12-20T03:00:00.123456Z");
    private static final Function<Set<Long>, Map<Long, Instant>> NO_GUESTS = ids -> {
        throw new AssertionError("guest lookup " + ids);
    };

    private final ConversationMetricsProcessor metrics = mock(ConversationMetricsProcessor.class);
    private final ConversationRecontactObservationProcessor observation = new ConversationRecontactObservationProcessor(metrics);

    @Test
    void passesTheStoredBoundsAndTheMaturityCutoffToTheCandidateQuery() {
        given(metrics.findRecontactCandidates(DAY_START, DAY_END, AS_OF, AS_OF.minus(Duration.ofDays(7)), Duration.ofDays(7).toSeconds(), 0, 500))
            .willReturn(List.of(
                candidate(1, null, DAY_START.plusSeconds(1), true),
                candidate(2, null, DAY_START.plusSeconds(2), false),
                candidate(3, null, DAY_START.plusSeconds(3), false)));

        assertThat(observation.read(DAY_START, DAY_END, AS_OF, 7, NO_GUESTS)).isEqualTo(new ConversationRecontactCounts(3, 1, 0));
    }

    @Test
    void guestTerminalsCountOnlyWhenTheSessionOutlivesTheWholeWindowAndTheRestAreCountedAsExcluded() {
        var terminalAt = Instant.parse("2026-12-10T05:00:00Z");
        var windowEnd = terminalAt.plus(Duration.ofDays(1));
        given(metrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(0L), eq(500))).willReturn(List.of(
            candidate(1, 11L, terminalAt, true),
            candidate(2, 12L, terminalAt, false),
            candidate(3, 13L, terminalAt, true),
            candidate(4, 14L, terminalAt, true),
            candidate(5, null, terminalAt, false)));
        var lookups = new ArrayList<Set<Long>>();
        Function<Set<Long>, Map<Long, Instant>> guests = ids -> {
            lookups.add(ids);
            // 11: 창 끝과 같은 만료는 창 전체 관측 · 12: 창 뒤 만료 · 13: 창 끝보다 이른 폐기 · 14: 세션 기록 없음
            return Map.of(11L, windowEnd, 12L, windowEnd.plusSeconds(1), 13L, windowEnd.minusNanos(1_000));
        };

        var counts = observation.read(DAY_START, DAY_END, AS_OF, 1, guests);

        assertThat(counts).isEqualTo(new ConversationRecontactCounts(3, 1, 2));
        assertThat(lookups).containsExactly(Set.of(11L, 12L, 13L, 14L));
    }

    @Test
    void withTheDefaultSevenDayWindowADayOfOnlyGuestTerminalsHasNoEligibleTerminalsButReportsTheExcludedGuests() {
        // 비회원 세션은 발급 후 7일에 만료하고 종료는 발급 뒤이므로, N = 7 이면 창 끝(종료 + 7일)이 언제나 만료보다 늦다.
        var issuedAt = DAY_START.minusSeconds(60);
        given(metrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(0L), eq(500))).willReturn(List.of(
            candidate(1, 21L, DAY_START, true),
            candidate(2, 22L, DAY_START.plusSeconds(30), false),
            candidate(3, 23L, DAY_END.minusSeconds(1), false)));
        Function<Set<Long>, Map<Long, Instant>> guests = ids -> Map.of(
            21L, issuedAt.plus(Duration.ofDays(7)), 22L, issuedAt.plus(Duration.ofDays(7)), 23L, DAY_START.plus(Duration.ofDays(7)));

        var counts = observation.read(DAY_START, DAY_END, AS_OF, 7, guests);

        assertThat(counts).isEqualTo(new ConversationRecontactCounts(0, 0, 3));
        var recontact = ConversationRecontact.observed(7, counts);
        assertThat(recontact.status()).isEqualTo(Status.NO_ELIGIBLE_TERMINALS);
        assertThat(recontact.counts().excludedGuestTerminalCount()).isEqualTo(3);
        assertThat(recontact.rate()).isNull();
    }

    @Test
    void pagesThroughFullBatchesAfterTheLastTerminalIdAndLooksUpGuestsPerBatch() {
        var terminalAt = Instant.parse("2026-12-10T05:00:00Z");
        var full = IntStream.rangeClosed(1, 500).mapToObj(id -> candidate(id, null, terminalAt, id % 2 == 0)).toList();
        given(metrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(0L), eq(500))).willReturn(full);
        given(metrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(500L), eq(500)))
            .willReturn(List.of(candidate(501, null, terminalAt, true), candidate(502, 31L, terminalAt, true)));
        var lookups = new ArrayList<Set<Long>>();
        Function<Set<Long>, Map<Long, Instant>> guests = ids -> {
            lookups.add(ids);
            return Map.of();
        };

        var counts = observation.read(DAY_START, DAY_END, AS_OF, 7, guests);

        assertThat(counts).isEqualTo(new ConversationRecontactCounts(501, 251, 1));
        assertThat(lookups).containsExactly(Set.of(31L));
        verify(metrics).findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(0L), eq(500));
        verify(metrics).findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(500L), eq(500));
        verifyNoMoreInteractions(metrics);
    }

    @Test
    void anImmatureOrEmptyStoredCohortReadsNothing() {
        // 가장 이른 종료(DAY_START)의 창 끝이 컷오프보다 1마이크로초 늦다.
        assertThat(observation.read(DAY_START, DAY_END, DAY_START.plus(Duration.ofDays(9)).minusNanos(1_000), 9, NO_GUESTS))
            .isEqualTo(new ConversationRecontactCounts(0, 0, 0));
        assertThat(observation.read(DAY_START.plusNanos(1), DAY_START.plusNanos(2), AS_OF, 1, NO_GUESTS))
            .isEqualTo(new ConversationRecontactCounts(0, 0, 0));
        verifyNoInteractions(metrics);
    }

    @Test
    void rejectsWindowsOutsideTheContract() {
        assertInvalid(DAY_START, DAY_END, AS_OF, 0);
        assertInvalid(DAY_END, DAY_START, AS_OF, 1);
        assertInvalid(DAY_START, DAY_START.plus(Duration.ofDays(31)).plusNanos(1), AS_OF, 1);
        assertInvalid(Instant.parse("0000-12-31T23:59:59Z"), DAY_END, AS_OF, 1);
        assertInvalid(DAY_START, DAY_END, Instant.parse("+10000-01-01T00:00:00Z"), 1);
        assertInvalid(null, DAY_END, AS_OF, 1);
        verifyNoInteractions(metrics);
    }

    private void assertInvalid(Instant from, Instant to, Instant asOf, int days) {
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> observation.read(from, to, asOf, days, NO_GUESTS))
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_WINDOW));
    }

    private static RecontactCandidate candidate(long terminalId, Long guestSessionId, Instant terminalAt, boolean recontacted) {
        return new RecontactCandidate(terminalId, guestSessionId, terminalAt, recontacted);
    }
}
