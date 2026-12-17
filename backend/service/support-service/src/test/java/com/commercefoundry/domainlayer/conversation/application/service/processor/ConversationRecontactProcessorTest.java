package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactProcessor.Day;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactProcessor.Window;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact.Status;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

/** 재문의 칸 판정은 저장소를 모른다 — 관측은 {@link ConversationRecontactObservationProcessorTest}, 날짜 반복 · 503 은 Facade 시험이 본다. */
class ConversationRecontactProcessorTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 서울 2026-12-16 12:00:00.1234567 — 12-08 은 다음 자정(12-09 00:00) + 7일 = 12-16 00:00 이라 관측이 끝났고 12-09 부터는 관측 중이다. */
    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 16, 12, 0, 0, 123_456_700, SEOUL);
    private static final Instant AS_OF = Instant.parse("2026-12-16T03:00:00.123456Z");

    @Test
    void disabledSettlesEveryDayWithoutAnObservationWindow() {
        var processor = new ConversationRecontactProcessor(new SupportRecontactMetricsProperties(false, 7));
        var from = LocalDate.of(2026, 11, 1);

        var result = processor.judge(from, from.plusDays(3), NOW);

        assertThat(result).containsExactly(
            new Day(from, ConversationRecontact.disabled(), null),
            new Day(from.plusDays(1), ConversationRecontact.disabled(), null),
            new Day(from.plusDays(2), ConversationRecontact.disabled(), null));
    }

    @Test
    void observingCoversTodayYesterdayAndTheDayWhoseWindowEndsAfterNow() {
        var processor = new ConversationRecontactProcessor(new SupportRecontactMetricsProperties(true, 7));
        var today = NOW.toLocalDate();

        var result = processor.judge(today.minusDays(7), today.plusDays(2), NOW);

        assertThat(result).extracting(Day::date).containsExactlyElementsOf(today.minusDays(7).datesUntil(today.plusDays(2)).toList());
        assertThat(result).allSatisfy(day -> {
            assertThat(day.settled()).isEqualTo(ConversationRecontact.observing(7));
            assertThat(day.window()).isNull();
        });
    }

    @Test
    void theDayWhoseWindowEndsExactlyAtNowGetsTheDayBoundsAndTruncatedCutoff() {
        var processor = new ConversationRecontactProcessor(new SupportRecontactMetricsProperties(true, 7));
        var date = LocalDate.of(2026, 12, 8);
        var boundary = date.plusDays(1 + 7).atStartOfDay(SEOUL);
        var dayStart = Instant.parse("2026-12-07T15:00:00Z");
        var dayEnd = Instant.parse("2026-12-08T15:00:00Z");

        assertThat(processor.judge(date, date.plusDays(1), boundary.minusNanos(1)))
            .containsExactly(new Day(date, ConversationRecontact.observing(7), null));
        assertThat(processor.judge(date, date.plusDays(1), boundary))
            .containsExactly(new Day(date, null, new Window(dayStart, dayEnd, boundary.toInstant(), 7)));
    }

    @Test
    void onlyMatureDaysGetAWindowEachWithItsOwnSeoulDayBounds() {
        var processor = new ConversationRecontactProcessor(new SupportRecontactMetricsProperties(true, 7));
        var first = LocalDate.of(2026, 12, 7);
        var second = first.plusDays(1);

        var result = processor.judge(first, second.plusDays(2), NOW);

        assertThat(result).containsExactly(
            new Day(first, null, new Window(Instant.parse("2026-12-06T15:00:00Z"), Instant.parse("2026-12-07T15:00:00Z"), AS_OF, 7)),
            new Day(second, null, new Window(Instant.parse("2026-12-07T15:00:00Z"), Instant.parse("2026-12-08T15:00:00Z"), AS_OF, 7)),
            new Day(second.plusDays(1), ConversationRecontact.observing(7), null));
    }

    @Test
    void combinesObservedCountsIntoTheStatusByTheDenominator() {
        var processor = new ConversationRecontactProcessor(new SupportRecontactMetricsProperties(true, 7));
        var window = new Window(Instant.parse("2026-12-06T15:00:00Z"), Instant.parse("2026-12-07T15:00:00Z"), AS_OF, 7);

        var none = processor.observed(window, new ConversationRecontactCounts(0, 0, 2));
        var some = processor.observed(window, new ConversationRecontactCounts(3, 1, 2));

        assertThat(none.status()).isEqualTo(Status.NO_ELIGIBLE_TERMINALS);
        assertThat(none.rate()).isNull();
        assertThat(some).isEqualTo(ConversationRecontact.observed(7, new ConversationRecontactCounts(3, 1, 2)));
        assertThat(some.rate()).isEqualTo(new BigDecimal("0.3333"));
    }

    @Test
    void aDayHasExactlyOneOfASettledStatusOrAWindow() {
        var date = LocalDate.of(2026, 12, 1);
        var window = new Window(Instant.EPOCH, Instant.EPOCH.plusSeconds(1), Instant.EPOCH, 7);

        assertThatIllegalArgumentException().isThrownBy(() -> new Day(date, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Day(date, ConversationRecontact.observing(7), window));
    }
}
