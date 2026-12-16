package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiFailurePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiCallOutcomes;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiResponse;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiResponse.Status;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ConversationAiResponseProcessorTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate NOV_29 = LocalDate.of(2026, 11, 29);
    private static final LocalDate NOV_30 = LocalDate.of(2026, 11, 30);
    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);
    private static final ConversationAiCallOutcomes NONE = new ConversationAiCallOutcomes(0, 0, 0, 0, 0, 0, 0);

    private final ConversationAiFailurePort source = mock(ConversationAiFailurePort.class);
    private final ConversationAiResponseProcessor processor = new ConversationAiResponseProcessor(source);

    @Test
    void readsOnlyDaysWhoseNextSeoulMidnightHasPassedWithAMicrosecondCutoff() {
        // 서울 12-01 00:00:00.0000009 — 11-30 은 막 끝났고 12-01 은 열려 있다.
        var now = ZonedDateTime.of(2026, 12, 1, 0, 0, 0, 900, SEOUL);
        var asOf = Instant.parse("2026-11-30T15:00:00Z");
        var outcomes = new ConversationAiCallOutcomes(3, 1, 0, 0, 1, 0, 0);
        when(source.read(NOV_29, DEC_1, asOf)).thenReturn(Optional.of(Map.of(NOV_29, NONE, NOV_30, outcomes)));

        var days = processor.read(NOV_29, DEC_1.plusDays(2), now);

        verify(source).read(NOV_29, DEC_1, asOf);
        assertThat(days).hasSize(4);
        assertThat(days.get(NOV_29)).isEqualTo(new ConversationAiResponse(Status.NO_ELIGIBLE_CALLS, NONE, asOf));
        assertThat(days.get(NOV_30)).isEqualTo(new ConversationAiResponse(Status.OBSERVED, outcomes, asOf));
        assertThat(days.get(DEC_1)).isEqualTo(ConversationAiResponse.dayOpen());
        assertThat(days.get(DEC_1.plusDays(1))).isEqualTo(ConversationAiResponse.dayOpen());
    }

    @Test
    void readsTheWholeWindowWhenItEndedBeforeToday() {
        var now = ZonedDateTime.of(2026, 12, 5, 9, 0, 0, 0, SEOUL);
        when(source.read(NOV_29, DEC_1, now.toInstant())).thenReturn(Optional.of(Map.of(NOV_29, NONE, NOV_30, NONE)));

        var days = processor.read(NOV_29, DEC_1, now);

        verify(source).read(NOV_29, DEC_1, now.toInstant());
        assertThat(days.values()).extracting(ConversationAiResponse::status).containsOnly(Status.NO_ELIGIBLE_CALLS);
    }

    @Test
    void neverCallsTheLedgerForOpenDaysOnly() {
        var now = ZonedDateTime.of(2026, 11, 29, 23, 59, 59, 999_999_999, SEOUL);

        var days = processor.read(NOV_29, DEC_1, now);

        assertThat(days.values()).extracting(ConversationAiResponse::status).containsOnly(Status.DAY_OPEN);
        verifyNoInteractions(source);
    }

    @Test
    void marksOnlyEndedDaysUnavailableWhenTheLedgerCannotBeRead() {
        var now = ZonedDateTime.of(2026, 11, 30, 12, 0, 0, 0, SEOUL);
        when(source.read(NOV_29, NOV_30, now.toInstant())).thenReturn(Optional.empty());

        var days = processor.read(NOV_29, DEC_1, now);

        assertThat(days.get(NOV_29)).isEqualTo(ConversationAiResponse.unavailable());
        assertThat(days.get(NOV_30)).isEqualTo(ConversationAiResponse.dayOpen());
    }

    @Test
    void failureRateUsesTheHandoffRateRepresentationAndNeverInventsZero() {
        assertThat(NONE.failureRate()).isNull();
        assertThat(NONE.provisional()).isFalse();
        var zeroFailures = new ConversationAiCallOutcomes(4, 0, 0, 0, 0, 9, 9);
        assertThat(zeroFailures.failureRate()).isEqualByComparingTo("0").hasScaleOf(4);
        var twoThirds = new ConversationAiCallOutcomes(1, 1, 0, 1, 3, 0, 0);
        assertThat(twoThirds.failureCount()).isEqualTo(2);
        assertThat(twoThirds.eligibleCallCount()).isEqualTo(3);
        assertThat(twoThirds.failureRate()).isEqualByComparingTo("0.6667");
        assertThat(twoThirds.provisional()).isTrue();
        var allFailed = new ConversationAiCallOutcomes(0, 1, 1, 1, 0, 0, 0);
        assertThat(allFailed.failureRate()).isEqualByComparingTo("1");
        assertThat(ConversationAiResponse.observed(allFailed, Instant.EPOCH).status()).isEqualTo(Status.OBSERVED);
        assertThat(ConversationAiResponse.observed(new ConversationAiCallOutcomes(0, 0, 0, 0, 5, 1, 1), Instant.EPOCH).status())
            .isEqualTo(Status.NO_ELIGIBLE_CALLS);
    }
}
