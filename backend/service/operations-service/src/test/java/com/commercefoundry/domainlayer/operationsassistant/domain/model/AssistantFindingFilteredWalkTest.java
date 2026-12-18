package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingFilteredWalk.Row;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation.Item;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 고른 행만 탐지 항목이 되는 순회 (#224 P2). 쪽 이음 · 진행 · 완전성은 원시 순회({@link AssistantFindingSourceWalk})와 같아야 하고,
 * 관측에는 기준 시간이 지난 행만 남아야 한다.
 */
class AssistantFindingFilteredWalkTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final Duration LAG = Duration.ofMinutes(1);
    private static final Duration LOOKBACK = Duration.ofDays(31);
    private static final Instant END = NOW.minus(LAG);

    private static AssistantFindingFilteredWalk filtered(int pageSize, int maxPages) {
        return AssistantFindingFilteredWalk.start(UNRESOLVED_RETURN, NOW, LAG, LOOKBACK, pageSize, maxPages);
    }

    private static AssistantFindingSourceWalk raw(int pageSize, int maxPages) {
        return AssistantFindingSourceWalk.start(UNRESOLVED_RETURN, NOW, LAG, LOOKBACK, pageSize, maxPages);
    }

    private static Instant at(long hoursAgo) {
        return END.minus(Duration.ofHours(hoursAgo));
    }

    private static Row due(long id, long hoursAgo, int stage, Severity severity) {
        return Row.of(new Item(id, at(hoursAgo), stage, severity));
    }

    private static Row notYetDue(long id, long hoursAgo) {
        return Row.notYetDue(id, at(hoursAgo));
    }

    @Test
    void onlySelectedRowsBecomeItemsButTheWindowAndCompletenessStayTheRawOnes() {
        var walk = filtered(50, 10);
        var rows = List.of(due(1L, 50, 1, Severity.WARNING), notYetDue(2L, 40), due(3L, 2, 3, Severity.CRITICAL));

        assertThat(walk.accept(rows, at(2), false)).isFalse();

        var observation = walk.observation();
        assertThat(observation.type()).isEqualTo(UNRESOLVED_RETURN);
        assertThat(observation.observedAt()).isEqualTo(NOW);
        assertThat(observation.windowStart()).isEqualTo(END.minus(LOOKBACK));
        assertThat(observation.windowEnd()).isEqualTo(END);
        assertThat(observation.complete()).isTrue();
        assertThat(observation.items()).containsExactly(new Item(1L, at(50), 1, Severity.WARNING), new Item(3L, at(2), 3, Severity.CRITICAL));
    }

    @Test
    void aNotYetDueLastRowStillMovesTheCursorToTheNextPage() {
        var walk = filtered(2, 10);

        assertThat(walk.accept(List.of(due(1L, 50, 1, Severity.WARNING), notYetDue(2L, 40)), at(40), true)).isTrue();
        assertThat(walk.nextFrom()).isEqualTo(at(40));
        assertThat(walk.nextCutoff()).isEqualTo(END);
        // 다음 쪽은 마지막 시각부터 다시 읽어 앞 쪽 마지막 행이 겹친다.
        assertThat(walk.accept(List.of(notYetDue(2L, 40), due(3L, 30, 2, Severity.WARNING)), at(30), true)).isTrue();
        assertThat(walk.accept(List.of(due(3L, 30, 2, Severity.WARNING)), at(30), false)).isFalse();

        assertThat(walk.finished()).isTrue();
        assertThat(walk.pages()).isEqualTo(3);
        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.items()).extracting(Item::sourceId).containsExactly(1L, 3L);
    }

    @Test
    void theFirstSightingOfASourceDecidesWhetherItIsAFinding() {
        var walk = filtered(2, 10);

        walk.accept(List.of(due(1L, 50, 1, Severity.WARNING), notYetDue(2L, 40)), at(40), true);
        // 겹친 행이 다음 쪽에서 다르게 판정돼도(쪽 사이 상태 변화) 처음 본 판정을 쓴다 — 원시 순회도 처음 본 행만 싣는다.
        walk.accept(List.of(due(2L, 40, 3, Severity.CRITICAL)), at(40), false);

        assertThat(walk.observation().items()).extracting(Item::sourceId).containsExactly(1L);
    }

    @Test
    void aCappedWalkKeepsTheRawIncompleteReasonAndWindow() {
        var walk = filtered(1, 1);
        var rawWalk = raw(1, 1);
        var row = notYetDue(1L, 50);

        boolean more = walk.accept(List.of(row), at(50), true);
        boolean rawMore = rawWalk.accept(List.of(new Item(1L, at(50), 1, Severity.INFO)), at(50), true);

        assertThat(more).isEqualTo(rawMore).isFalse();
        var observation = walk.observation();
        var rawObservation = rawWalk.observation();
        assertThat(observation.incompleteReason()).isEqualTo(rawObservation.incompleteReason()).isNotNull();
        assertThat(observation.complete()).isEqualTo(rawObservation.complete());
        assertThat(observation.windowStart()).isEqualTo(rawObservation.windowStart());
        assertThat(observation.windowEnd()).isEqualTo(rawObservation.windowEnd());
        assertThat(observation.coveredUntil()).as("잘린 순회의 해소 구간을 그대로 넘긴다").isEqualTo(rawObservation.coveredUntil());
        assertThat(observation.items()).isEmpty();
    }

    @Test
    void anOutOfOrderPageIsRejectedByTheRawWalk() {
        var walk = filtered(50, 10);
        var outOfOrder = List.of(due(2L, 10, 1, Severity.WARNING), due(1L, 20, 1, Severity.WARNING));

        assertThatThrownBy(() -> walk.accept(outOfOrder, at(20), false)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void aRowMustCarryAFindingOfTheSameSourceAndTime() {
        var item = new Item(1L, at(10), 1, Severity.WARNING);

        assertThatIllegalArgumentException().isThrownBy(() -> new Row(2L, at(10), item));
        assertThatIllegalArgumentException().isThrownBy(() -> new Row(1L, at(11), item));
        assertThatIllegalArgumentException().isThrownBy(() -> Row.notYetDue(0L, at(10)));
        assertThat(new Row(1L, at(10), item).finding()).isEqualTo(item);
    }
}
