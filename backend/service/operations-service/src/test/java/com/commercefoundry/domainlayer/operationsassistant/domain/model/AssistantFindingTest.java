package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Status;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** 탐지 결과 · 스캔 상태 · 관측 입력의 허용 / 거절 전이 (#224 P1-2). */
class AssistantFindingTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final Instant OCCURRED = NOW.minus(Duration.ofHours(49));

    private static AssistantFindingObservation.Item item(long sourceId, int stage, Severity severity) {
        return new AssistantFindingObservation.Item(sourceId, OCCURRED, stage, severity);
    }

    private static AssistantFinding opened() {
        return withVersion(AssistantFinding.open(10L, OVERDUE_FULFILLMENT, item(7L, 1, Severity.WARNING), NOW), 0L);
    }

    private static AssistantFinding withVersion(AssistantFinding finding, Long version) {
        return new AssistantFinding(finding.id(), finding.type(), finding.sourceId(), finding.status(), finding.stage(), finding.severity(),
            finding.alertedStage(), finding.observedCount(), finding.occurredAt(), finding.firstDetectedAt(), finding.lastSeenAt(), finding.resolvedAt(),
            version);
    }

    @Test
    void openedFindingWaitsForAnAlert() {
        var finding = AssistantFinding.open(10L, OVERDUE_FULFILLMENT, item(7L, 1, Severity.WARNING), NOW);

        assertThat(finding.status()).isEqualTo(Status.OPEN);
        assertThat(finding.alertedStage()).isNull();
        assertThat(finding.observedCount()).isEqualTo(1);
        assertThat(finding.firstDetectedAt()).isEqualTo(NOW);
        assertThat(finding.lastSeenAt()).isEqualTo(NOW);
        assertThat(finding.resolvedAt()).isNull();
        assertThat(finding.version()).isNull();
        assertThat(finding.alertPending()).isTrue();
    }

    @Test
    void observingAnOpenFindingKeepsTheAlertAndCountsTheScan() {
        var alerted = opened().markAlerted();
        var later = NOW.plusSeconds(600);

        var observed = alerted.observe(new AssistantFindingObservation.Item(7L, OCCURRED.plusSeconds(1), 1, Severity.WARNING), later);

        assertThat(observed.status()).isEqualTo(Status.OPEN);
        assertThat(observed.alertedStage()).isEqualTo(1);
        assertThat(observed.observedCount()).isEqualTo(2);
        assertThat(observed.occurredAt()).isEqualTo(OCCURRED.plusSeconds(1));
        assertThat(observed.firstDetectedAt()).isEqualTo(NOW);
        assertThat(observed.lastSeenAt()).isEqualTo(later);
        assertThat(observed.version()).isEqualTo(0L);
        assertThat(observed.alertPending()).isFalse();
    }

    @Test
    void higherStageWaitsForAnotherAlert() {
        var escalated = opened().markAlerted().observe(item(7L, 2, Severity.CRITICAL), NOW.plusSeconds(60));

        assertThat(escalated.severity()).isEqualTo(Severity.CRITICAL);
        assertThat(escalated.alertPending()).isTrue();
        assertThat(escalated.markAlerted().alertedStage()).isEqualTo(2);
    }

    @Test
    void aLowerStageLowersTheAlertedStageSoAReEscalationAlertsAgain() {
        // 환불 실패(3) 알림 → 재시도로 대기(2) → 다시 실패(3): 재실패를 같은 회차에서 다시 알린다.
        var failed = opened().observe(item(7L, 3, Severity.CRITICAL), NOW.plusSeconds(60)).markAlerted();

        var retried = failed.observe(item(7L, 2, Severity.WARNING), NOW.plusSeconds(120));

        assertThat(retried.alertedStage()).isEqualTo(2);
        assertThat(retried.alertPending()).as("내려간 것은 알리지 않는다").isFalse();

        var failedAgain = retried.observe(item(7L, 3, Severity.CRITICAL), NOW.plusSeconds(180));

        assertThat(failedAgain.alertPending()).isTrue();
        assertThat(failedAgain.markAlerted().alertedStage()).isEqualTo(3);
    }

    @Test
    void lowerStageDoesNotWaitForAnAlert() {
        var escalated = opened().observe(item(7L, 3, Severity.CRITICAL), NOW).markAlerted();

        assertThat(escalated.observe(item(7L, 2, Severity.WARNING), NOW.plusSeconds(1)).alertPending()).isFalse();
    }

    @Test
    void openFindingCanBeResolvedOrExpiredOnce() {
        var resolved = opened().resolve(NOW.plusSeconds(60));
        var expired = opened().expire(NOW.plusSeconds(60));

        assertThat(resolved.status()).isEqualTo(Status.RESOLVED);
        assertThat(resolved.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(resolved.alertPending()).isFalse();
        assertThat(expired.status()).isEqualTo(Status.EXPIRED);
        assertThat(expired.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
        for (var closed : List.of(resolved, expired)) {
            assertThatThrownBy(() -> closed.resolve(NOW.plusSeconds(120))).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> closed.expire(NOW.plusSeconds(120))).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(closed::markAlerted).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void closedFindingSeenAgainOpensANewEpisodeWaitingForAnAlert() {
        var later = NOW.plusSeconds(3600);
        for (var closed : List.of(opened().markAlerted().resolve(NOW.plusSeconds(60)), opened().markAlerted().expire(NOW.plusSeconds(60)))) {
            var reopened = closed.observe(item(7L, 1, Severity.WARNING), later);

            assertThat(reopened.id()).isEqualTo(10L);
            assertThat(reopened.status()).isEqualTo(Status.OPEN);
            assertThat(reopened.alertedStage()).isNull();
            assertThat(reopened.observedCount()).isEqualTo(1);
            assertThat(reopened.firstDetectedAt()).isEqualTo(later);
            assertThat(reopened.resolvedAt()).isNull();
            assertThat(reopened.version()).isEqualTo(0L);
            assertThat(reopened.alertPending()).isTrue();
        }
    }

    @Test
    void alreadyAlertedStageIsRejected() {
        var alerted = opened().markAlerted();

        assertThatThrownBy(alerted::markAlerted).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void clockSkewDoesNotMoveTimesBackwards() {
        var earlier = NOW.minusSeconds(30);

        var observed = opened().observe(item(7L, 1, Severity.WARNING), earlier);
        var resolved = opened().resolve(earlier);

        assertThat(observed.lastSeenAt()).isEqualTo(NOW);
        assertThat(resolved.resolvedAt()).isEqualTo(NOW);
    }

    @Test
    void observingAnotherSourceIsRejected() {
        assertThatThrownBy(() -> opened().observe(item(8L, 1, Severity.WARNING), NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void invalidFindingsAreRejected() {
        assertThatThrownBy(() -> new AssistantFinding(0, OVERDUE_FULFILLMENT, 7, Status.OPEN, 1, Severity.INFO, null, 1, OCCURRED, NOW, NOW, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFinding(1, OVERDUE_FULFILLMENT, 7, Status.OPEN, 0, Severity.INFO, null, 1, OCCURRED, NOW, NOW, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFinding(1, OVERDUE_FULFILLMENT, 7, Status.OPEN, 1, Severity.INFO, 0, 1, OCCURRED, NOW, NOW, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFinding(1, OVERDUE_FULFILLMENT, 7, Status.OPEN, 1, Severity.INFO, null, 1, OCCURRED, NOW.plusSeconds(1), NOW, null,
            null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFinding(1, OVERDUE_FULFILLMENT, 7, Status.OPEN, 1, Severity.INFO, null, 1, OCCURRED, NOW, NOW, NOW, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFinding(1, OVERDUE_FULFILLMENT, 7, Status.RESOLVED, 1, Severity.INFO, null, 1, OCCURRED, NOW, NOW, null, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void observationAcceptsOnlyDistinctSourcesInsideTheWindowAndTruncatesToMicros() {
        var start = NOW.minus(Duration.ofDays(31));
        var end = NOW.minus(Duration.ofHours(48));
        var observedAt = NOW.plusNanos(999);

        var observation = AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, observedAt, start, end, List.of(item(7L, 1, Severity.WARNING)));

        assertThat(observation.observedAt()).isEqualTo(NOW);
        assertThat(observation.complete()).isTrue();
        assertThat(AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, NOW, start, end, List.of(), "MAX_PAGES").complete()).isFalse();
        assertThatThrownBy(() -> AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, NOW, start, end,
            List.of(item(7L, 1, Severity.WARNING), item(7L, 2, Severity.WARNING)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, NOW, start, end,
            List.of(new AssistantFindingObservation.Item(7L, end, 1, Severity.WARNING)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, NOW, start, end,
            List.of(new AssistantFindingObservation.Item(7L, start.minusNanos(1000), 1, Severity.WARNING)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, NOW, end, start, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, end.minusSeconds(1), start, end, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, NOW, start, end, List.of(), "max pages"))
            .isInstanceOf(IllegalArgumentException.class);
        var tooMany = LongStream.rangeClosed(1, AssistantFindingObservation.MAX_ITEMS + 1)
            .mapToObj(id -> new AssistantFindingObservation.Item(id, OCCURRED, 1, Severity.INFO)).toList();
        assertThatThrownBy(() -> AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, NOW, start, end, tooMany))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, NOW, start, end, Collections.singletonList(null)))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AssistantFindingObservation.Item(0L, OCCURRED, 1, Severity.INFO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFindingObservation.Item(7L, OCCURRED, 0, Severity.INFO)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void scanAcceptsOnlyNewerObservationsAndKeepsTheCompletenessInvariant() {
        var start = NOW.minus(Duration.ofDays(31));
        var end = NOW.minus(Duration.ofHours(48));
        var first = AssistantFindingScan.first(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, NOW, start, end, List.of()));

        assertThat(first.lastCompleteScanAt()).isEqualTo(NOW);
        assertThat(first.incompleteReason()).isNull();
        assertThat(first.accepts(NOW)).isFalse();
        assertThat(first.accepts(NOW.plusNanos(1000))).isTrue();

        var later = NOW.plusSeconds(600);
        var incomplete = first.accept(AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, later, start, end, List.of(), "MAX_PAGES"));
        assertThat(incomplete.lastScanAt()).isEqualTo(later);
        assertThat(incomplete.lastCompleteScanAt()).isEqualTo(NOW);
        assertThat(incomplete.incompleteReason()).isEqualTo("MAX_PAGES");

        var failed = incomplete.fail(later.plusSeconds(600), "SOURCE_UNAVAILABLE");
        assertThat(failed.lastCompleteScanAt()).isEqualTo(NOW);
        assertThat(failed.incompleteReason()).isEqualTo("SOURCE_UNAVAILABLE");

        var complete = failed.accept(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, later.plusSeconds(1200), start, end, List.of()));
        assertThat(complete.lastCompleteScanAt()).isEqualTo(later.plusSeconds(1200));
        assertThat(complete.incompleteReason()).isNull();

        assertThatThrownBy(() -> complete.accept(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, later, start, end, List.of())))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> complete.fail(later, "SOURCE_UNAVAILABLE")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new AssistantFindingScan(OVERDUE_FULFILLMENT, NOW, null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFindingScan(OVERDUE_FULFILLMENT, NOW, NOW, "MAX_PAGES", null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void lastAlertTimeDoesNotMoveBackwards() {
        var scan = AssistantFindingScan.firstFailure(OVERDUE_FULFILLMENT, NOW, "SOURCE_UNAVAILABLE").alerted(NOW.plusSeconds(60));

        assertThat(scan.alerted(NOW).lastAlertAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(scan.alerted(NOW.plusSeconds(120)).lastAlertAt()).isEqualTo(NOW.plusSeconds(120));
    }
}
