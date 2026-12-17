package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.application.info.HandoffObservationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.HandoffObservationInfo.Item;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffObservationCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationHandoffObservationReadPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.WaitingHandoffQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.BusinessHoursState;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 시험 값은 합성 일정(UTC 수요일 09:00-18:00)이다 — 실제 쇼핑몰 영업시간이 아니다. */
class ConversationHandoffObservationProcessorTest {

    private static final Instant OPENED = Instant.parse("2026-12-16T09:00:00Z");
    private static final Instant WEDNESDAY_NOON = Instant.parse("2026-12-16T12:00:00Z");
    private static final Instant WEDNESDAY_NIGHT = Instant.parse("2026-12-16T20:00:00Z");

    private final ConversationHandoffObservationReadPort readPort = mock(ConversationHandoffObservationReadPort.class);

    @Test
    void notConfiguredCountsFromTheHandoffRequest() {
        Instant cutoff = WEDNESDAY_NIGHT.minusSeconds(30 * 60);
        when(readPort.findWaitingRequestedAtOrBefore(cutoff, null, 11)).thenReturn(List.of(row(7, "2026-12-16T02:00:00Z"), row(8, "2026-12-16T19:00:00Z")));

        var info = processor(disabled(), WEDNESDAY_NIGHT).observe(30, 10, null);

        assertThat(info).isEqualTo(new HandoffObservationInfo(WEDNESDAY_NIGHT, BusinessHoursState.NOT_CONFIGURED,
            List.of(item(7, "2026-12-16T02:00:00Z", "2026-12-16T02:00:00Z"), item(8, "2026-12-16T19:00:00Z", "2026-12-16T19:00:00Z")), false));
    }

    /** 개장 전에 접수된 대기는 개장 시각부터 센다 — 정렬은 DB 의 요청 시각 순 그대로다(같은 개장 시각에 묶인 행은 요청 시각 순). */
    @Test
    void openHoursCountFromTheLaterOfRequestAndOpening() {
        Instant cutoff = WEDNESDAY_NOON.minusSeconds(60 * 60);
        when(readPort.findWaitingRequestedAtOrBefore(cutoff, null, 11)).thenReturn(List.of(
            row(1, "2026-12-15T20:00:00Z"), row(2, "2026-12-16T03:00:00Z"), row(3, "2026-12-16T10:30:00Z")));

        var info = processor(enabled(), WEDNESDAY_NOON).observe(60, 10, null);

        assertThat(info.businessHours()).isEqualTo(BusinessHoursState.OPEN);
        assertThat(info.observedAt()).isEqualTo(WEDNESDAY_NOON);
        assertThat(info.items()).containsExactly(
            item(1, "2026-12-15T20:00:00Z", OPENED.toString()), item(2, "2026-12-16T03:00:00Z", OPENED.toString()),
            item(3, "2026-12-16T10:30:00Z", "2026-12-16T10:30:00Z"));
        assertThat(info.hasMore()).isFalse();
    }

    /** 개장 뒤 minWait 이 아직 안 지났으면 어떤 대기도 조건을 만족할 수 없어 DB 를 읽지 않는다. */
    @Test
    void openHoursShorterThanTheMinimumWaitReadNothing() {
        var info = processor(enabled(), OPENED.plusSeconds(29 * 60)).observe(30, 10, null);

        assertThat(info).isEqualTo(HandoffObservationInfo.empty(OPENED.plusSeconds(29 * 60), BusinessHoursState.OPEN));
        verifyNoInteractions(readPort);
    }

    @Test
    void openHoursExactlyTheMinimumWaitAfterOpeningQueryAtTheBoundary() {
        Instant now = OPENED.plusSeconds(30 * 60);
        when(readPort.findWaitingRequestedAtOrBefore(OPENED, null, 11)).thenReturn(List.of(row(4, "2026-12-16T08:00:00Z")));

        var info = processor(enabled(), now).observe(30, 10, null);

        assertThat(info.items()).containsExactly(item(4, "2026-12-16T08:00:00Z", OPENED.toString()));
    }

    /** 밤사이 재알림 없음 — 영업시간 밖이면 DB 를 읽지 않고 비운다. */
    @Test
    void closedHoursReturnNothingWithoutReading() {
        var info = processor(enabled(), WEDNESDAY_NIGHT).observe(30, 10, null);

        assertThat(info).isEqualTo(HandoffObservationInfo.empty(WEDNESDAY_NIGHT, BusinessHoursState.CLOSED));
        verifyNoInteractions(readPort);
    }

    @Test
    void readsOneExtraRowToTellWhetherThereIsMore() {
        Instant cutoff = WEDNESDAY_NIGHT.minusSeconds(60);
        when(readPort.findWaitingRequestedAtOrBefore(cutoff, null, 3)).thenReturn(List.of(
            row(1, "2026-12-16T01:00:00Z"), row(2, "2026-12-16T02:00:00Z"), row(3, "2026-12-16T03:00:00Z")));

        var info = processor(disabled(), WEDNESDAY_NIGHT).observe(1, 2, null);

        assertThat(info.items()).extracting(Item::conversationId).containsExactly(1L, 2L);
        assertThat(info.hasMore()).isTrue();
    }

    @Test
    void truncatesTheObservationToMicroseconds() {
        Instant now = WEDNESDAY_NIGHT.plusNanos(1_234_567);
        Instant truncated = WEDNESDAY_NIGHT.plusNanos(1_234_000);
        when(readPort.findWaitingRequestedAtOrBefore(truncated.minusSeconds(60), null, 51)).thenReturn(List.of());

        var info = processor(disabled(), now).observe(1, 50, null);

        assertThat(info.observedAt()).isEqualTo(truncated);
        verify(readPort).findWaitingRequestedAtOrBefore(truncated.minusSeconds(60), null, 51);
    }

    /** 커서는 그대로 읽기 포트에 넘긴다 — 시각은 마이크로초로 버린 값이다. 경계 · 영업시간 판정은 커서와 무관하다. */
    @Test
    void passesTheCursorTruncatedToMicroseconds() {
        Instant cutoff = WEDNESDAY_NOON.minusSeconds(60 * 60);
        var cursor = new HandoffObservationCursor(Instant.parse("2026-12-16T03:00:00.000001999Z"), 2);
        var truncated = new HandoffObservationCursor(Instant.parse("2026-12-16T03:00:00.000001Z"), 2);
        when(readPort.findWaitingRequestedAtOrBefore(cutoff, truncated, 3)).thenReturn(List.of(row(5, "2026-12-16T03:00:00.000001Z"), row(3, "2026-12-16T10:30:00Z")));

        var info = processor(enabled(), WEDNESDAY_NOON).observe(60, 2, cursor);

        assertThat(cursor.handoffRequestedAt()).isEqualTo(Instant.parse("2026-12-16T03:00:00.000001Z"));
        assertThat(info.items()).containsExactly(item(5, "2026-12-16T03:00:00.000001Z", OPENED.toString()), item(3, "2026-12-16T10:30:00Z", "2026-12-16T10:30:00Z"));
        assertThat(info.hasMore()).isFalse();
        verify(readPort).findWaitingRequestedAtOrBefore(cutoff, truncated, 3);
    }

    @Test
    void closedHoursReturnNothingEvenWithACursor() {
        var info = processor(enabled(), WEDNESDAY_NIGHT).observe(30, 10, new HandoffObservationCursor(OPENED, 1));

        assertThat(info).isEqualTo(HandoffObservationInfo.empty(WEDNESDAY_NIGHT, BusinessHoursState.CLOSED));
        verifyNoInteractions(readPort);
    }

    @Test
    void openingLaterThanTheCutoffReturnsNothingEvenWithACursor() {
        var info = processor(enabled(), OPENED.plusSeconds(10 * 60)).observe(30, 10, new HandoffObservationCursor(OPENED.minusSeconds(3600), 1));

        assertThat(info).isEqualTo(HandoffObservationInfo.empty(OPENED.plusSeconds(10 * 60), BusinessHoursState.OPEN));
        verifyNoInteractions(readPort);
    }

    /** 영업 구간이 31일 넘게 이어져 시작을 찾지 못하면(OPEN 인데 openedAt 이 빔) 대기 시작점은 요청 시각이다. */
    @Test
    void openRunLongerThanTheSearchWindowCountsFromTheHandoffRequest() {
        Instant now = Instant.parse("2026-12-21T01:00:00Z");
        Instant cutoff = now.minusSeconds(30 * 60);
        when(readPort.findWaitingRequestedAtOrBefore(cutoff, null, 11)).thenReturn(List.of(row(9, "2026-10-01T00:00:00Z"), row(10, "2026-12-20T23:00:00Z")));

        var info = processor(alwaysOpen(), now).observe(30, 10, null);

        assertThat(info).isEqualTo(new HandoffObservationInfo(now, BusinessHoursState.OPEN,
            List.of(item(9, "2026-10-01T00:00:00Z", "2026-10-01T00:00:00Z"), item(10, "2026-12-20T23:00:00Z", "2026-12-20T23:00:00Z")), false));
    }

    @ParameterizedTest
    @CsvSource({"0,10", "1441,10", "30,0", "30,101"})
    void refusesOutOfRangeArguments(int minWaitMinutes, int size) {
        var processor = processor(disabled(), WEDNESDAY_NIGHT);

        assertThatThrownBy(() -> processor.observe(minWaitMinutes, size, null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(readPort);
    }

    private ConversationHandoffObservationProcessor processor(SupportBusinessHoursProperties properties, Instant now) {
        return new ConversationHandoffObservationProcessor(properties, Clock.fixed(now, ZoneOffset.UTC), readPort);
    }

    private static SupportBusinessHoursProperties enabled() {
        return new SupportBusinessHoursProperties(true, "UTC", Map.of(DayOfWeek.WEDNESDAY, "09:00-18:00"), "", null);
    }

    private static SupportBusinessHoursProperties alwaysOpen() {
        Map<DayOfWeek, String> everyDay = new EnumMap<>(DayOfWeek.class);
        Arrays.stream(DayOfWeek.values()).forEach(day -> everyDay.put(day, "00:00-00:00"));
        return new SupportBusinessHoursProperties(true, "UTC", everyDay, "", null);
    }

    private static SupportBusinessHoursProperties disabled() {
        return new SupportBusinessHoursProperties(false, null, null, null, null);
    }

    private static WaitingHandoffQueryResult row(long id, String requestedAt) {
        return new WaitingHandoffQueryResult(id, Instant.parse(requestedAt));
    }

    private static Item item(long id, String requestedAt, String waitingSince) {
        return new Item(id, Instant.parse(requestedAt), Instant.parse(waitingSince));
    }
}
