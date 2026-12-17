package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.HandoffNoticeInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffNoticeCode;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 시험 값은 합성 일정(UTC 수요일 09:00-18:00)이다 — 실제 쇼핑몰 영업시간이 아니다. */
class ConversationHandoffNoticeProcessorTest {

    private static final Instant WEDNESDAY_NOON = Instant.parse("2026-12-16T12:00:00Z");
    private static final Instant WEDNESDAY_NIGHT = Instant.parse("2026-12-16T20:00:00Z");

    @Test
    void waitingConversationWithinHoursGetsTheClosingTime() {
        var notice = processor(enabled("30"), WEDNESDAY_NOON).noticeFor(conversation(ConversationStatus.WAITING_AGENT));

        assertThat(notice).contains(new HandoffNoticeInfo(HandoffNoticeCode.RECEIVED_WITHIN_HOURS, null, Instant.parse("2026-12-16T18:00:00Z"), 30));
    }

    /** 영업시간 밖에서는 예상 응답 시간을 싣지 않는다 — 다음 영업 시작 시각과 같이 나가면 고객이 헷갈린다. */
    @Test
    void waitingConversationOutsideHoursGetsTheNextOpeningWithoutExpectedMinutes() {
        var notice = processor(enabled("30"), WEDNESDAY_NIGHT).noticeFor(conversation(ConversationStatus.WAITING_AGENT));

        assertThat(notice).contains(new HandoffNoticeInfo(HandoffNoticeCode.RECEIVED_OUTSIDE_HOURS, Instant.parse("2026-12-23T09:00:00Z"), null, null));
    }

    @ParameterizedTest
    @EnumSource(value = ConversationStatus.class, names = "WAITING_AGENT", mode = EnumSource.Mode.EXCLUDE)
    void otherStatesGetNoNotice(ConversationStatus status) {
        assertThat(processor(enabled("30"), WEDNESDAY_NIGHT).noticeFor(conversation(status))).isEmpty();
    }

    @Test
    void disabledBusinessHoursNeverJudge() {
        var disabled = new SupportBusinessHoursProperties(false, null, null, null, null);
        Clock clock = mock(Clock.class);

        assertThat(new ConversationHandoffNoticeProcessor(disabled, clock).noticeFor(conversation(ConversationStatus.WAITING_AGENT))).isEmpty();
        verifyNoInteractions(clock);
    }

    @Test
    void calculationFailureOnlyDropsTheNotice() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenThrow(new DateTimeException("instant out of range"), new IllegalStateException("unexpected"));
        var processor = new ConversationHandoffNoticeProcessor(enabled("30"), clock);

        // 시각 계산 한계(WARN)도, 그 밖의 버그(ERROR)도 이관 · 조회를 실패시키지 않고 안내만 뺀다
        assertThat(processor.noticeFor(conversation(ConversationStatus.WAITING_AGENT))).isEmpty();
        assertThat(processor.noticeFor(conversation(ConversationStatus.WAITING_AGENT))).isEmpty();
    }

    private static SupportBusinessHoursProperties enabled(String expectedResponseMinutes) {
        return new SupportBusinessHoursProperties(true, "UTC", Map.of(DayOfWeek.WEDNESDAY, "09:00-18:00"), "", expectedResponseMinutes);
    }

    private static ConversationHandoffNoticeProcessor processor(SupportBusinessHoursProperties properties, Instant now) {
        return new ConversationHandoffNoticeProcessor(properties, Clock.fixed(now, ZoneOffset.UTC));
    }

    private static ConversationInfo conversation(ConversationStatus status) {
        return new ConversationInfo(11L, ConversationLocale.KO, ConversationChannel.WEB, status, 3);
    }
}
