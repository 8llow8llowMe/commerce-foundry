package com.commercefoundry.domainlayer.notification.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 상담 장기 미수락 재알림(#471 PR-2b) 판정 경계 — 경과 {@code [interval, interval × (maxCount + 1))}. */
class CsHandoffReminderPolicyTest {
    private static final Instant SINCE = Instant.parse("2026-12-16T09:00:00Z");
    private static final Duration INTERVAL = Duration.ofMinutes(30);
    private final CsHandoffReminderPolicy policy = new CsHandoffReminderPolicy(INTERVAL, 3);

    @Test
    void dueFromTheIntervalInclusive() {
        assertThat(policy.isDue(SINCE.plus(INTERVAL).minusNanos(1), SINCE)).isFalse();
        assertThat(policy.isDue(SINCE.plus(INTERVAL), SINCE)).isTrue();
    }

    @Test
    void notDueFromTheUpperBoundInclusive() {
        assertThat(policy.giveUpAfter()).isEqualTo(Duration.ofMinutes(120));
        assertThat(policy.isDue(SINCE.plus(Duration.ofMinutes(120)).minusNanos(1), SINCE)).isTrue();
        assertThat(policy.isDue(SINCE.plus(Duration.ofMinutes(120)), SINCE)).isFalse();
    }

    @Test
    void waitingSinceAfterObservationIsNotDue() {
        assertThat(policy.isDue(SINCE, SINCE.plusSeconds(1))).isFalse();
    }

    @Test
    void minWaitMinutesIsTheInterval() {
        assertThat(policy.minWaitMinutes()).isEqualTo(30);
        assertThat(new CsHandoffReminderPolicy(Duration.ofDays(1), 1).minWaitMinutes()).isEqualTo(1440);
        assertThat(new CsHandoffReminderPolicy(Duration.ofMinutes(1), 10).giveUpAfter()).isEqualTo(Duration.ofMinutes(11));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT59S", "PT90S", "PT30M0.5S", "PT24H1M", "-PT30M"})
    void intervalMustBeWholeMinutesWithinOneDay(String interval) {
        assertThatThrownBy(() -> new CsHandoffReminderPolicy(Duration.parse(interval), 3)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 11})
    void maxCountIsBounded(int maxCount) {
        assertThatThrownBy(() -> new CsHandoffReminderPolicy(INTERVAL, maxCount)).isInstanceOf(IllegalArgumentException.class);
    }

    /** 페이지마다 그 요청의 관측 시각으로 잰다. 페이지 사이 재이관으로 같은 대화가 다시 보여도 한 번이다. */
    @Test
    void picksDueConversationsInOrderAcrossPagesOnce() {
        Instant first = SINCE.plus(Duration.ofMinutes(60));
        Instant second = first.plusSeconds(5);
        var page1 = new CsHandoffWaitingPage(first, List.of(
            waiting(1, SINCE.minus(Duration.ofHours(5))),                         // 상한 지남
            waiting(2, first.minus(Duration.ofMinutes(120))),                     // 상한 정각 — 제외
            waiting(3, first.minus(Duration.ofMinutes(119))),
            waiting(4, first.minus(INTERVAL))), true);
        var page2 = new CsHandoffWaitingPage(second, List.of(
            waiting(5, second.minus(INTERVAL).plusNanos(1)),                      // 간격 직전 — 제외
            waiting(3, second.minus(INTERVAL))), false);

        assertThat(policy.dueConversationIds(List.of(page1, page2))).containsExactly(3L, 4L);
    }

    @Test
    void pageRejectsHasMoreWithoutItemsAndGivesTheLastItemAsCursor() {
        assertThatThrownBy(() -> new CsHandoffWaitingPage(SINCE, List.of(), true)).isInstanceOf(IllegalArgumentException.class);
        var page = new CsHandoffWaitingPage(SINCE.plusSeconds(60), List.of(waiting(7, SINCE), waiting(9, SINCE)), true);
        assertThat(page.nextCursor()).isEqualTo(new CsHandoffWaitingPage.Cursor(SINCE, 9));
        assertThat(new CsHandoffWaitingPage(SINCE, List.of(), false).nextCursor()).isNull();
        assertThatThrownBy(() -> new CsHandoffWaitingPage.Waiting(1, SINCE, SINCE.minusNanos(1))).isInstanceOf(IllegalArgumentException.class);
    }

    private static CsHandoffWaitingPage.Waiting waiting(long conversationId, Instant waitingSince) {
        return new CsHandoffWaitingPage.Waiting(conversationId, waitingSince, waitingSince);
    }
}
