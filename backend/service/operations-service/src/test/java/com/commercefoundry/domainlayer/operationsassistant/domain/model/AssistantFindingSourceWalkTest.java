package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 시각 커서 순회 (#224 P1-3). 원천은 포함 시작 시각만 받으므로 쪽 경계의 겹침 · 한 시각 묶음 · 쪽 수 상한을 걸러 낸다.
 * {@link Source} 는 order {@code overdue-fulfillment-candidates} 계약(기준 시각 · 아이디 오름차순, {@code [from, cutoff)}, 잘림 = 더 있음)을 흉내 낸다.
 */
class AssistantFindingSourceWalkTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00.123456789Z");
    private static final Duration THRESHOLD = Duration.ofHours(48);
    private static final Duration LOOKBACK = Duration.ofDays(31);
    private static final Instant END = NOW.truncatedTo(ChronoUnit.MICROS).minus(THRESHOLD);
    private static final Instant START = END.minus(LOOKBACK);

    private static AssistantFindingSourceWalk walk(int pageSize, int maxPages) {
        return AssistantFindingSourceWalk.start(OVERDUE_FULFILLMENT, NOW, THRESHOLD, LOOKBACK, pageSize, maxPages);
    }

    private static AssistantFindingObservation.Item row(long id, long hoursAgo) {
        return new AssistantFindingObservation.Item(id, END.minus(Duration.ofHours(hoursAgo)), 1, Severity.WARNING);
    }

    @Test
    void theWindowEndsAtTheThresholdAndSpansTheLookbackInMicros() {
        var walk = walk(50, 10);

        assertThat(walk.observedAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
        assertThat(walk.windowEnd()).isEqualTo(END);
        assertThat(walk.windowStart()).isEqualTo(START);
        assertThat(walk.nextFrom()).isEqualTo(START);
        assertThat(walk.nextCutoff()).isEqualTo(END);
        assertThat(walk.pageSize()).isEqualTo(50);
    }

    @Test
    void anUntruncatedFirstPageIsACompleteObservation() {
        var walk = walk(50, 10);
        var rows = List.of(row(7L, 3), row(8L, 1));

        assertThat(walk.accept(rows, rows.getLast().occurredAt(), false)).isFalse();

        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.windowStart()).isEqualTo(START);
        assertThat(observation.windowEnd()).isEqualTo(END);
        assertThat(observation.coveredUntil()).as("완전 관측은 창 전체에서 해소를 판정한다").isEqualTo(END);
        assertThat(observation.items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(7L, 8L);
    }

    @Test
    void anEmptyPageIsACompleteObservationWithNothingSeen() {
        var walk = walk(50, 10);

        assertThat(walk.accept(List.of(), null, false)).isFalse();

        assertThat(walk.observation().complete()).isTrue();
        assertThat(walk.observation().items()).isEmpty();
    }

    @Test
    void theNextPageRestartsAtTheLastRawTimeAndOverlapsAreDroppedById() {
        var source = new Source(row(1L, 9), row(2L, 8), row(3L, 8), row(4L, 7), row(5L, 6));
        var walk = walk(3, 10);

        var pages = source.walk(walk);

        // [1,2,3] → 8시간 전부터 [2,3,4] → 7시간 전부터 [4,5](잘리지 않음)
        assertThat(pages).isEqualTo(3);
        assertThat(source.requests.get(1)).isEqualTo(new Source.Request(row(3L, 8).occurredAt(), END));
        assertThat(source.requests.get(2)).isEqualTo(new Source.Request(row(4L, 7).occurredAt(), END));
        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(1L, 2L, 3L, 4L, 5L);
    }

    @Test
    void pageSizeOneWalksEveryOrderByProbingEachApprovalTime() {
        var source = new Source(row(1L, 9), row(2L, 8), row(3L, 7));
        var walk = walk(1, 10);

        var pages = source.walk(walk);

        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(1L, 2L, 3L);
        // 쪽 1 → 확인 1 → 쪽 2 → 확인 2 → 쪽 3(잘리지 않음)
        assertThat(pages).isEqualTo(5);
        assertThat(source.requests.get(1)).isEqualTo(new Source.Request(row(1L, 9).occurredAt(), row(1L, 9).occurredAt().plus(1, ChronoUnit.MICROS)));
        assertThat(source.requests.get(2).fromInclusive()).isEqualTo(row(1L, 9).occurredAt().plus(1, ChronoUnit.MICROS));
    }

    @Test
    void aGroupThatFitsInOnePageIsReadPastAfterTheProbe() {
        var source = new Source(row(1L, 8), row(2L, 8), row(3L, 7));
        var walk = walk(2, 10);

        source.walk(walk);

        assertThat(walk.observation().complete()).isTrue();
        assertThat(walk.observation().items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(1L, 2L, 3L);
    }

    @Test
    void aGroupLargerThanAPageCannotBeWalkedAndStopsWithoutProgress() {
        var source = new Source(row(1L, 8), row(2L, 8), row(3L, 8), row(4L, 7));
        var walk = walk(2, 10);

        source.walk(walk);

        var observation = walk.observation();
        assertThat(observation.complete()).isFalse();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.NO_PROGRESS);
        assertThat(observation.items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(1L, 2L);
        // 8시간 전 묶음은 다 읽지 못했다 — 그 시각 자체는 해소 판정 구간에서 뺀다.
        assertThat(observation.coveredUntil()).isEqualTo(row(1L, 8).occurredAt());
    }

    @Test
    void reachingThePageLimitStopsAsAnIncompleteObservation() {
        var source = new Source(row(1L, 9), row(2L, 8), row(3L, 7), row(4L, 6), row(5L, 5));
        var walk = walk(2, 2);

        var pages = source.walk(walk);

        assertThat(pages).isEqualTo(2);
        var observation = walk.observation();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        assertThat(observation.items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(1L, 2L, 3L);
        // [1,2] → 8시간 전부터 [2,3] 에서 멈춤. 다음 시작(7시간 전)에 걸린 묶음은 쪽 경계에서 잘렸을 수 있어 그 시각은 빼고 그 앞까지가 완전 관측이다.
        assertThat(observation.coveredUntil()).isEqualTo(row(3L, 7).occurredAt()).isEqualTo(walk.nextFrom());
        assertThat(observation.items()).filteredOn(item -> item.occurredAt().isBefore(observation.coveredUntil()))
            .extracting(AssistantFindingObservation.Item::sourceId).containsExactly(1L, 2L);
    }

    @Test
    void aPageLimitHitRightAfterOpeningAProbeCoversOnlyTheTimeBeforeTheGroup() {
        var source = new Source(row(9L, 10), row(1L, 8), row(2L, 8), row(3L, 7));
        var walk = walk(2, 2);

        source.walk(walk);

        // [9,1] → 8시간 전부터 [1,2](한 시각, 잘림) → 확인 조회를 열자마자 쪽 수 상한. 8시간 전 묶음은 아직 다 읽지 않았다.
        var observation = walk.observation();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        assertThat(observation.coveredUntil()).isEqualTo(row(1L, 8).occurredAt());
    }

    @Test
    void aPageLimitHitRightAfterAFinishedProbeCoversTheWholeProbedTime() {
        var source = new Source(row(1L, 8), row(2L, 8), row(3L, 7));
        var walk = walk(2, 2);

        source.walk(walk);

        // [1,2](한 시각, 잘림) → 확인 조회 [8h, 8h + 1µs) 가 잘리지 않아 8시간 전 묶음은 다 읽었다 → 그 바로 다음 시각까지가 완전 관측이다.
        var observation = walk.observation();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        assertThat(observation.coveredUntil()).isEqualTo(row(1L, 8).occurredAt().plus(1, ChronoUnit.MICROS));
    }

    @Test
    void aTruncatedPageWithNothingNewStopsWithoutProgressAndKeepsTheEarlierCoverage() {
        var walk = walk(2, 10);
        assertThat(walk.accept(List.of(row(1L, 9), row(2L, 8)), row(2L, 8).occurredAt(), true)).isTrue();

        // 쪽 사이에 원천이 바뀌어(주문 1의 승인 시각이 뒤로 옮겨짐) 잘린 쪽에 새 주문이 하나도 없다 — 커서를 옮기지 않고 멈춘다.
        var moved = new AssistantFindingObservation.Item(1L, row(1L, 7).occurredAt(), 1, Severity.WARNING);
        assertThat(walk.accept(List.of(row(2L, 8), moved), moved.occurredAt(), true)).isFalse();

        var observation = walk.observation();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.NO_PROGRESS);
        assertThat(observation.coveredUntil()).isEqualTo(row(2L, 8).occurredAt());
        assertThat(observation.items()).extracting(AssistantFindingObservation.Item::occurredAt).containsExactly(row(1L, 9).occurredAt(), row(2L, 8).occurredAt());
    }

    @Test
    void aProbeThatReachesTheWindowEndFinishesAsComplete() {
        var last = END.minus(1, ChronoUnit.MICROS);
        var first = new AssistantFindingObservation.Item(1L, last, 1, Severity.WARNING);
        var second = new AssistantFindingObservation.Item(2L, last, 1, Severity.WARNING);
        var walk = walk(2, 10);

        // 창 끝 바로 앞 한 시각의 쪽이 잘렸다(세 번째 주문이 있었다) → 확인 조회 [last, END).
        assertThat(walk.accept(List.of(first, second), last, true)).isTrue();
        assertThat(walk.nextFrom()).isEqualTo(last);
        assertThat(walk.nextCutoff()).isEqualTo(END);
        // 그 사이 세 번째 주문이 출고돼 확인 조회가 잘리지 않았다 — 다음 시작이 창 끝과 같아져 더 읽을 것 없이 완전 관측으로 끝난다.
        assertThat(walk.accept(List.of(first, second), last, false)).isFalse();

        assertThat(walk.nextFrom()).isEqualTo(END);
        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.coveredUntil()).isEqualTo(END);
        assertThat(walk.pages()).isEqualTo(2);
    }

    @Test
    void pagesOutsideTheRequestedRangeOrOutOfOrderOrWithAWrongCursorAreRejected() {
        var outside = new AssistantFindingObservation.Item(9L, END, 1, Severity.WARNING);
        assertThatIllegalArgumentException().isThrownBy(() -> walk(50, 10).accept(List.of(outside), END, false));
        var early = new AssistantFindingObservation.Item(9L, START.minusNanos(1_000), 1, Severity.WARNING);
        assertThatIllegalArgumentException().isThrownBy(() -> walk(50, 10).accept(List.of(early), early.occurredAt(), false));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(50, 10).accept(List.of(row(8L, 1), row(7L, 2)), row(7L, 2).occurredAt(), false));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(50, 10).accept(List.of(row(8L, 1), row(7L, 1)), row(7L, 1).occurredAt(), false));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(50, 10).accept(List.of(row(7L, 2)), row(7L, 1).occurredAt(), false));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(1, 10).accept(List.of(row(7L, 2), row(8L, 1)), row(8L, 1).occurredAt(), false));
    }

    @Test
    void aFinishedWalkCannotAcceptAndAnUnfinishedWalkHasNoObservation() {
        var walk = walk(50, 10);
        assertThatThrownBy(walk::observation).isInstanceOf(IllegalStateException.class);

        walk.accept(List.of(), null, false);
        assertThatThrownBy(() -> walk.accept(List.of(), null, false)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theScanSizeIsBoundedByTheObservationLimit() {
        assertThatIllegalArgumentException().isThrownBy(() -> walk(0, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(50, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> walk(50, AssistantFindingObservation.MAX_ITEMS / 50 + 1));
        assertThatIllegalArgumentException().isThrownBy(() -> AssistantFindingSourceWalk.start(OVERDUE_FULFILLMENT, NOW, Duration.ZERO, LOOKBACK, 50, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> AssistantFindingSourceWalk.start(OVERDUE_FULFILLMENT, NOW, THRESHOLD, Duration.ZERO, 50, 10));
    }

    /** order 원천 계약 흉내: {@code [from, cutoff)} 안을 기준 시각 · 아이디 오름차순으로 limit 개, 더 있으면 잘림. */
    private static final class Source {

        private final List<AssistantFindingObservation.Item> rows;
        private final List<Request> requests = new ArrayList<>();

        private Source(AssistantFindingObservation.Item... rows) {
            this.rows = Arrays.stream(rows)
                .sorted(Comparator.comparing(AssistantFindingObservation.Item::occurredAt).thenComparingLong(AssistantFindingObservation.Item::sourceId))
                .toList();
        }

        /** 순회가 끝날 때까지 쪽을 넘기고 읽은 쪽 수를 돌려준다. */
        private int walk(AssistantFindingSourceWalk walk) {
            boolean more;
            do {
                var request = new Request(walk.nextFrom(), walk.nextCutoff());
                requests.add(request);
                var matching = rows.stream()
                    .filter(row -> !row.occurredAt().isBefore(request.fromInclusive()) && row.occurredAt().isBefore(request.cutoffExclusive()))
                    .toList();
                var page = matching.subList(0, Math.min(walk.pageSize(), matching.size()));
                more = walk.accept(page, page.isEmpty() ? null : page.getLast().occurredAt(), matching.size() > page.size());
            } while (more);
            return requests.size();
        }

        private record Request(Instant fromInclusive, Instant cutoffExclusive) {
        }
    }
}
