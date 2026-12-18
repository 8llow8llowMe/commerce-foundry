package com.commercefoundry.domainlayer.notification.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 상담 장기 미수락 재알림(#471 PR-2b) 판정 경계 — 대기 경과 {@code [interval, interval × (maxCount + 1))}, 이관 경과 {@code < giveUpAfter}. */
class CsHandoffReminderPolicyTest {
    private static final Instant SINCE = Instant.parse("2026-12-16T09:00:00Z");
    private static final Duration INTERVAL = Duration.ofMinutes(30);
    private static final Duration GIVE_UP = Duration.ofDays(3);
    private final CsHandoffReminderPolicy policy = new CsHandoffReminderPolicy(INTERVAL, 3, GIVE_UP);

    @Test
    void dueFromTheIntervalInclusive() {
        assertThat(policy.isDue(SINCE.plus(INTERVAL).minusNanos(1), SINCE, SINCE)).isFalse();
        assertThat(policy.isDue(SINCE.plus(INTERVAL), SINCE, SINCE)).isTrue();
    }

    @Test
    void notDueFromTheUpperBoundInclusive() {
        assertThat(policy.dueUntil()).isEqualTo(Duration.ofMinutes(120));
        assertThat(policy.isDue(SINCE.plus(Duration.ofMinutes(120)).minusNanos(1), SINCE, SINCE)).isTrue();
        assertThat(policy.isDue(SINCE.plus(Duration.ofMinutes(120)), SINCE, SINCE)).isFalse();
    }

    /** 대기 시작점이 개장 · 점심 뒤마다 다시 잡혀도 이관 요청 뒤 giveUpAfter 가 지나면 더는 알리지 않는다 — 정각부터 제외. */
    @Test
    void notDueOnceGiveUpAfterHasPassedSinceTheHandoffEvenIfTheWaitRestarted() {
        Instant observedAt = SINCE.plus(GIVE_UP);
        Instant reopened = observedAt.minus(Duration.ofMinutes(45));      // 오늘 개장 뒤 45분 — 대기 경과만 보면 후보다
        assertThat(policy.isDue(observedAt.minusNanos(1), SINCE, reopened)).isTrue();
        assertThat(policy.isDue(observedAt, SINCE, reopened)).isFalse();
        assertThat(policy.isDue(observedAt.plus(Duration.ofDays(1)), SINCE, reopened.plus(Duration.ofDays(1)))).isFalse();
    }

    @Test
    void waitingSinceAfterObservationIsNotDue() {
        assertThat(policy.isDue(SINCE, SINCE, SINCE.plusSeconds(1))).isFalse();
    }

    @Test
    void minWaitMinutesIsTheInterval() {
        assertThat(policy.minWaitMinutes()).isEqualTo(30);
        assertThat(new CsHandoffReminderPolicy(Duration.ofDays(1), 1, GIVE_UP).minWaitMinutes()).isEqualTo(1440);
        assertThat(new CsHandoffReminderPolicy(Duration.ofMinutes(1), 10, GIVE_UP).dueUntil()).isEqualTo(Duration.ofMinutes(11));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT59S", "PT90S", "PT30M0.5S", "PT24H1M", "-PT30M"})
    void intervalMustBeWholeMinutesWithinOneDay(String interval) {
        assertThatThrownBy(() -> new CsHandoffReminderPolicy(Duration.parse(interval), 3, GIVE_UP)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 11})
    void maxCountIsBounded(int maxCount) {
        assertThatThrownBy(() -> new CsHandoffReminderPolicy(INTERVAL, maxCount, GIVE_UP)).isInstanceOf(IllegalArgumentException.class);
    }

    /** 1시간~30일, 그리고 한 대기 구간의 횟수 상한(interval × (maxCount + 1)) 이상 — 경계값은 받아들인다. */
    @Test
    void giveUpAfterIsBoundedAndNotShorterThanOneWaitingSegment() {
        assertThat(new CsHandoffReminderPolicy(Duration.ofMinutes(1), 1, Duration.ofHours(1)).giveUpAfter()).isEqualTo(Duration.ofHours(1));
        assertThat(new CsHandoffReminderPolicy(Duration.ofDays(1), 10, Duration.ofDays(30)).giveUpAfter()).isEqualTo(Duration.ofDays(30));
        assertThat(new CsHandoffReminderPolicy(INTERVAL, 3, Duration.ofHours(2)).giveUpAfter()).isEqualTo(Duration.ofHours(2));
        assertThatThrownBy(() -> new CsHandoffReminderPolicy(INTERVAL, 3, Duration.ofHours(2).minusNanos(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsHandoffReminderPolicy(Duration.ofMinutes(1), 1, Duration.ofHours(1).minusNanos(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsHandoffReminderPolicy(Duration.ofMinutes(1), 1, Duration.ofDays(30).plusNanos(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CsHandoffReminderPolicy(INTERVAL, 3, null)).isInstanceOf(NullPointerException.class);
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
            waiting(4, first.minus(INTERVAL)),
            new CsHandoffWaitingPage.Waiting(8, first.minus(GIVE_UP), first.minus(INTERVAL))), true);   // 이관 뒤 포기 시간 정각 — 제외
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
