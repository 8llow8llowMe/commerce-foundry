package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor.RecontactCandidate;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact.Status;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ConversationRecontactProcessorTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 서울 2026-12-16 12:00:00.1234567 — 12-08 은 다음 자정(12-09 00:00) + 7일 = 12-16 00:00 이라 관측이 끝났고 12-09 부터는 관측 중이다. */
    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 16, 12, 0, 0, 123_456_700, SEOUL);
    private static final Instant AS_OF = Instant.parse("2026-12-16T03:00:00.123456Z");
    private static final Function<Set<Long>, Map<Long, Instant>> NO_GUESTS = ids -> {
        throw new AssertionError("guest lookup " + ids);
    };

    private final ConversationMetricsProcessor metrics = mock(ConversationMetricsProcessor.class);
    private final ConversationRecontactObservationProcessor observation = new ConversationRecontactObservationProcessor(metrics);

    @Test
    void disabledReadsNothingAndReportsEveryDayDisabled() {
        var processor = new ConversationRecontactProcessor(observation, new SupportRecontactMetricsProperties(false, 7));
        var from = LocalDate.of(2026, 11, 1);

        var result = processor.read(from, from.plusDays(3), NOW, NO_GUESTS);

        assertThat(result).containsOnlyKeys(from, from.plusDays(1), from.plusDays(2))
            .allSatisfy((date, recontact) -> assertThat(recontact).isEqualTo(ConversationRecontact.disabled()));
        verifyNoInteractions(metrics);
    }

    @Test
    void observingCoversTodayYesterdayAndTheDayWhoseWindowEndsAfterNow() {
        var processor = new ConversationRecontactProcessor(observation, new SupportRecontactMetricsProperties(true, 7));
        var today = NOW.toLocalDate();

        var result = processor.read(today.minusDays(7), today.plusDays(2), NOW, NO_GUESTS);

        assertThat(result.keySet()).containsExactlyElementsOf(today.minusDays(7).datesUntil(today.plusDays(2)).toList());
        assertThat(result.values()).allSatisfy(recontact -> assertThat(recontact).isEqualTo(ConversationRecontact.observing(7)));
        verifyNoInteractions(metrics);
    }

    @Test
    void theDayWhoseWindowEndsExactlyAtNowIsObservedWithTheDayBoundsAndTruncatedCutoff() {
        var processor = new ConversationRecontactProcessor(observation, new SupportRecontactMetricsProperties(true, 7));
        var date = LocalDate.of(2026, 12, 8);
        var boundary = date.plusDays(1 + 7).atStartOfDay(SEOUL);
        var dayStart = Instant.parse("2026-12-07T15:00:00Z");
        var dayEnd = Instant.parse("2026-12-08T15:00:00Z");
        given(metrics.findRecontactCandidates(dayStart, dayEnd, boundary.toInstant(), dayEnd, Duration.ofDays(7).toSeconds(), 0, 500))
            .willReturn(List.of(candidate(1, null, dayEnd.minusNanos(1_000), true)));

        assertThat(processor.read(date, date.plusDays(1), boundary.minusNanos(1), NO_GUESTS).get(date)).isEqualTo(ConversationRecontact.observing(7));
        verifyNoInteractions(metrics);

        var observed = processor.read(date, date.plusDays(1), boundary, NO_GUESTS).get(date);

        assertThat(observed).isEqualTo(ConversationRecontact.observed(7, new ConversationRecontactCounts(1, 1)));
        assertThat(observed.rate()).isEqualTo(new BigDecimal("1.0000"));
    }

    @Test
    void readsOnlyMatureDaysEachWithItsOwnSeoulDayBounds() {
        var processor = new ConversationRecontactProcessor(observation, new SupportRecontactMetricsProperties(true, 7));
        var first = LocalDate.of(2026, 12, 7);
        var second = first.plusDays(1);
        given(metrics.findRecontactCandidates(eq(Instant.parse("2026-12-06T15:00:00Z")), eq(Instant.parse("2026-12-07T15:00:00Z")), eq(AS_OF),
            eq(AS_OF.minus(Duration.ofDays(7))), eq(Duration.ofDays(7).toSeconds()), eq(0L), eq(500))).willReturn(List.of());
        given(metrics.findRecontactCandidates(eq(Instant.parse("2026-12-07T15:00:00Z")), eq(Instant.parse("2026-12-08T15:00:00Z")), eq(AS_OF),
            eq(AS_OF.minus(Duration.ofDays(7))), eq(Duration.ofDays(7).toSeconds()), eq(0L), eq(500))).willReturn(List.of(
                candidate(1, null, Instant.parse("2026-12-08T01:00:00Z"), true),
                candidate(2, null, Instant.parse("2026-12-08T02:00:00Z"), false),
                candidate(3, null, Instant.parse("2026-12-08T03:00:00Z"), false)));

        var result = processor.read(first, second.plusDays(2), NOW, NO_GUESTS);

        assertThat(result.get(first).status()).isEqualTo(Status.NO_ELIGIBLE_TERMINALS);
        assertThat(result.get(first)).isEqualTo(ConversationRecontact.observed(7, new ConversationRecontactCounts(0, 0)));
        assertThat(result.get(first).rate()).isNull();
        assertThat(result.get(second)).isEqualTo(ConversationRecontact.observed(7, new ConversationRecontactCounts(3, 1)));
        assertThat(result.get(second).rate()).isEqualTo(new BigDecimal("0.3333"));
        assertThat(result.get(second.plusDays(1))).isEqualTo(ConversationRecontact.observing(7));
        verify(metrics, never()).findRecontactCandidates(eq(Instant.parse("2026-12-08T15:00:00Z")), any(), any(), any(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void guestTerminalsCountOnlyWhenTheSessionOutlivesTheWholeWindow() {
        var processor = new ConversationRecontactProcessor(observation, new SupportRecontactMetricsProperties(true, 1));
        var date = LocalDate.of(2026, 12, 10);
        var terminalAt = Instant.parse("2026-12-10T05:00:00Z");
        var windowEnd = terminalAt.plus(Duration.ofDays(1));
        given(metrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(0L), eq(500))).willReturn(List.of(
            candidate(1, 11L, terminalAt, true),
            candidate(2, 12L, terminalAt, false),
            candidate(3, 13L, terminalAt, true),
            candidate(4, 14L, terminalAt, true)));
        var lookups = new ArrayList<Set<Long>>();
        Function<Set<Long>, Map<Long, Instant>> guests = ids -> {
            lookups.add(ids);
            // 11: 창 끝과 같은 만료는 창 전체 관측 · 12: 창 뒤 만료 · 13: 창 끝보다 이른 폐기 · 14: 세션 기록 없음
            return Map.of(11L, windowEnd, 12L, windowEnd.plusSeconds(1), 13L, windowEnd.minusNanos(1_000));
        };

        var result = processor.read(date, date.plusDays(1), NOW, guests).get(date);

        assertThat(result).isEqualTo(ConversationRecontact.observed(1, new ConversationRecontactCounts(2, 1)));
        assertThat(result.rate()).isEqualTo(new BigDecimal("0.5000"));
        assertThat(lookups).containsExactly(Set.of(11L, 12L, 13L, 14L));
    }

    @Test
    void pagesThroughFullBatchesAfterTheLastTerminalId() {
        var processor = new ConversationRecontactProcessor(observation, new SupportRecontactMetricsProperties(true, 7));
        var date = LocalDate.of(2026, 12, 1);
        var terminalAt = Instant.parse("2026-12-01T05:00:00Z");
        var full = IntStream.rangeClosed(1, 500).mapToObj(id -> candidate(id, null, terminalAt, id % 2 == 0)).toList();
        given(metrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(0L), eq(500))).willReturn(full);
        given(metrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(500L), eq(500)))
            .willReturn(List.of(candidate(501, null, terminalAt, true)));

        var result = processor.read(date, date.plusDays(1), NOW, NO_GUESTS).get(date);

        assertThat(result).isEqualTo(ConversationRecontact.observed(7, new ConversationRecontactCounts(501, 251)));
        assertThat(result.rate()).isEqualTo(new BigDecimal("0.5010"));
        verify(metrics).findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(0L), eq(500));
        verify(metrics).findRecontactCandidates(any(), any(), any(), any(), anyLong(), eq(500L), eq(500));
        verifyNoMoreInteractions(metrics);
    }

    private static RecontactCandidate candidate(long terminalId, Long guestSessionId, Instant terminalAt, boolean recontacted) {
        return new RecontactCandidate(terminalId, guestSessionId, terminalAt, recontacted);
    }
}
