package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** 원천 아이디 keyset 순회 (#224 P3-2) — 창 · 커서 · 완전 관측 · 쪽 수 상한의 해소 없음(coveredUntil = 창 시작) · 순서 · 창 · 쪽 크기 위반 거절. */
class AssistantFindingKeysetWalkTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00.123456789Z");
    private static final AssistantFindingType TYPE = AssistantFindingType.REPEATED_CANCELLATION;

    private static AssistantFindingKeysetWalk walk(int pageSize, int maxPages) {
        return AssistantFindingKeysetWalk.start(TYPE, NOW, Duration.ofMinutes(1), Duration.ofDays(30), pageSize, maxPages);
    }

    private static AssistantFindingObservation.Item item(long id, Instant at) {
        return new AssistantFindingObservation.Item(id, at, 1, AssistantFinding.Severity.WARNING);
    }

    private static List<AssistantFindingObservation.Item> items(long fromId, long toId, Instant at) {
        return LongStream.rangeClosed(fromId, toId).mapToObj(id -> item(id, at)).toList();
    }

    @Test
    void theWindowEndsOneMinuteBeforeTheObservationAndStartsTheWindowLengthBeforeIt() {
        var walk = walk(50, 10);

        var at = Instant.parse("2026-12-17T03:00:00.123456Z");
        assertThat(walk.observedAt()).isEqualTo(at);
        assertThat(walk.windowEnd()).isEqualTo(at.minus(Duration.ofMinutes(1)));
        assertThat(walk.windowStart()).isEqualTo(at.minus(Duration.ofDays(30)));
        assertThat(walk.afterSourceId()).isZero();
        assertThat(walk.pageSize()).isEqualTo(50);
    }

    @Test
    void anUntruncatedPageCompletesTheWalkAndResolvesTheWholeWindow() {
        var walk = walk(2, 10);
        var at = NOW.minus(Duration.ofDays(1));

        assertThat(walk.accept(items(5, 6, at), true)).isTrue();
        assertThat(walk.afterSourceId()).isEqualTo(6);
        assertThat(walk.accept(List.of(item(9, at)), false)).isFalse();

        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.coveredUntil()).isEqualTo(observation.windowEnd());
        assertThat(observation.items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(5L, 6L, 9L);
        assertThat(walk.pages()).isEqualTo(2);
        assertThatIllegalStateException().isThrownBy(() -> walk.accept(List.of(), false));
    }

    @Test
    void anEmptyFirstPageIsACompleteEmptyObservation() {
        var walk = walk(50, 10);

        assertThat(walk.accept(List.of(), false)).isFalse();

        assertThat(walk.observation().complete()).isTrue();
        assertThat(walk.observation().items()).isEmpty();
    }

    @Test
    void reachingThePageLimitStopsWithMaxPagesAndResolvesNothing() {
        var walk = walk(2, 2);
        var at = NOW.minus(Duration.ofHours(3));

        assertThat(walk.accept(items(1, 2, at), true)).isTrue();
        assertThat(walk.accept(items(3, 4, at), true)).isFalse();

        var observation = walk.observation();
        assertThat(observation.complete()).isFalse();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        // 회원 순서로 멈춘 자리는 시각 축의 경계가 아니다 — 해소 판정 구간이 비어 있다.
        assertThat(observation.coveredUntil()).isEqualTo(observation.windowStart());
        assertThat(observation.items()).hasSize(4);
    }

    @Test
    void pagesThatBreakTheKeysetOrTheWindowOrTheSizeAreRejected() {
        var at = NOW.minus(Duration.ofHours(3));
        var first = walk(2, 10);
        first.accept(items(5, 6, at), true);
        // 커서 이하 · 같은 아이디 · 내림차순
        assertThatIllegalArgumentException().isThrownBy(() -> first.accept(List.of(item(6, at)), false));
        assertThatIllegalArgumentException().isThrownBy(() -> first.accept(List.of(item(4, at)), false));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(2, 10).accept(List.of(item(8, at), item(7, at)), false));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(2, 10).accept(List.of(item(7, at), item(7, at)), false));
        // 창 밖
        var walk = walk(2, 10);
        assertThatIllegalArgumentException().isThrownBy(() -> walk.accept(List.of(item(1, walk.windowEnd())), false));
        assertThatIllegalArgumentException().isThrownBy(() -> walk.accept(List.of(item(1, walk.windowStart().minusNanos(1_000))), false));
        // 쪽 크기 초과 · 잘렸는데 쪽 크기 미만 · 잘린 빈 쪽
        assertThatIllegalArgumentException().isThrownBy(() -> walk(2, 10).accept(items(1, 3, at), false));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(2, 10).accept(items(1, 1, at), true));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(2, 10).accept(List.of(), true));
        assertThatIllegalStateException().isThrownBy(() -> walk(2, 10).observation());
    }

    @Test
    void invalidSettingsAreRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> AssistantFindingKeysetWalk.start(TYPE, NOW, Duration.ZERO, Duration.ofDays(1), 50, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> AssistantFindingKeysetWalk.start(TYPE, NOW, Duration.ofMinutes(1), Duration.ofMinutes(1), 50, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> AssistantFindingKeysetWalk.start(TYPE, NOW, Duration.ofMinutes(1), Duration.ofDays(1), 0, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> AssistantFindingKeysetWalk.start(TYPE, NOW, Duration.ofMinutes(1), Duration.ofDays(1), 50, 101));
        assertThatIllegalArgumentException().isThrownBy(() -> AssistantFindingKeysetWalk.start(TYPE, Instant.EPOCH.plusSeconds(60), Duration.ofSeconds(1),
            Duration.ofDays(1), 50, 10));
    }
}
