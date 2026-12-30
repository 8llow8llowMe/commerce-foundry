package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot.ScanState.COMPLETED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot.ScanState.INCOMPLETE;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot.ScanState.NEVER_COMPLETED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot.ScanState;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 저장된 건수를 어디까지 믿을 수 있는지 — 스캔 행에서 세 상태를 가른다. */
class AssistantFindingOpenSnapshotTest {

    private static final AssistantFindingType TYPE = AssistantFindingType.OVERDUE_FULFILLMENT;
    private static final Instant FIRST = Instant.parse("2026-12-30T01:00:00Z");
    private static final Instant SECOND = FIRST.plusSeconds(600);
    private static final AssistantFindingOpenCounts NONE = new AssistantFindingOpenCounts(0, 0, 0);
    private static final AssistantFindingOpenCounts SOME = new AssistantFindingOpenCounts(0, 1, 0);

    static Stream<Arguments> scans() {
        var completed = new AssistantFindingScan(TYPE, FIRST, FIRST, null, null, 0L);
        return Stream.of(
            Arguments.of("스캔 전", null, NEVER_COMPLETED, null),
            Arguments.of("원천 실패만 있었다", AssistantFindingScan.firstFailure(TYPE, FIRST, "SOURCE_UNAVAILABLE"), NEVER_COMPLETED, null),
            Arguments.of("쪽 수 상한에서 멈추기만 했다", new AssistantFindingScan(TYPE, SECOND, null, "MAX_PAGES", null, 1L), NEVER_COMPLETED, null),
            Arguments.of("끝까지 갔다", completed, COMPLETED, FIRST),
            Arguments.of("한 번 끝까지 간 뒤 원천이 실패했다", completed.fail(SECOND, "SOURCE_UNAVAILABLE"), INCOMPLETE, FIRST));
    }

    @ParameterizedTest(name = "{0} → {2}")
    @MethodSource("scans")
    @DisplayName("끝까지 간 적이 없을 때만 0건을 모른다고 하고, 마지막 스캔이 끝까지 가지 않았으면 빠진 건이 있을 수 있다")
    void tellsHowFarTheCountsCanBeTrusted(String name, AssistantFindingScan scan, ScanState state, Instant lastCompleteScanAt) {
        var empty = AssistantFindingOpenSnapshot.of(NONE, scan);
        var found = AssistantFindingOpenSnapshot.of(SOME, scan);

        assertThat(empty).isEqualTo(new AssistantFindingOpenSnapshot(NONE, state, lastCompleteScanAt));
        assertThat(empty.countUnknown()).isEqualTo(state == NEVER_COMPLETED);
        assertThat(found.countUnknown()).isFalse();
        assertThat(found.mayMissFindings()).isEqualTo(state != COMPLETED);
    }

    @Test
    @DisplayName("마지막 완료 시각은 끝까지 간 적이 없을 때만 없다")
    void requiresTheCompletionTimeExactlyWhenAScanCompleted() {
        assertThatThrownBy(() -> new AssistantFindingOpenSnapshot(NONE, NEVER_COMPLETED, FIRST)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFindingOpenSnapshot(NONE, COMPLETED, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFindingOpenSnapshot(NONE, INCOMPLETE, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("심각도는 급한 것부터 센다")
    void ordersEverySeverityByUrgency() {
        assertThat(AssistantFindingOpenCounts.MOST_URGENT_FIRST).containsExactly(AssistantFinding.Severity.CRITICAL, AssistantFinding.Severity.WARNING,
            AssistantFinding.Severity.INFO);
    }
}
