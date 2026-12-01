package com.commercefoundry.domainlayer.notification.domain.model;

import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Category.ORDER_CLEANUP_FAILED;
import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Category.PERMANENT_DIVERGENCE;
import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Category.RESTORATION_FAILED;
import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Signal.OPENED;
import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Signal.REPEATED;
import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Signal.RESOLVED;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Bucket;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Decision;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Settings;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.State;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Timing;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ManualRefundAlertPolicyTest {

    private static final Instant START = Instant.parse("2026-12-01T00:00:00Z");
    private static final Settings SETTINGS = new Settings(Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(5));

    @Test
    void firstPositiveSampleSetsBaselineAndNextAdvancedSampleOpensOnlyAffectedCategories() {
        Decision first = decide(null, 10, START, 1, 1, 1);
        assertThat(first.state().lastGeneration()).isEqualTo(10);
        assertThat(first.state().lastAlertAt()).isEmpty();
        assertThat(first.signals()).isEmpty();

        Instant nextTime = START.plusSeconds(60);
        Decision next = decide(first.state(), 13, nextTime, 1, 0, 1);
        assertThat(next.signals()).containsExactlyInAnyOrderEntriesOf(Map.of(PERMANENT_DIVERGENCE, OPENED, ORDER_CLEANUP_FAILED, OPENED));
        assertThat(next.state().lastAlertAt()).containsExactlyInAnyOrderEntriesOf(Map.of(PERMANENT_DIVERGENCE, nextTime, ORDER_CLEANUP_FAILED, nextTime));
    }

    @Test
    void suppressedSampleKeepsLastAlertAndCategoriesRepeatOrResolveIndependently() {
        State opened = activeState();
        Instant openTime = START.plusSeconds(10);
        Instant almost = openTime.plusSeconds(59);
        Decision suppressed = decide(opened, 3, almost, 1, 0, 0);
        assertThat(suppressed.signals()).isEmpty();
        assertThat(suppressed.state().lastAlertAt()).containsEntry(PERMANENT_DIVERGENCE, openTime);

        Instant edge = openTime.plusSeconds(60);
        Decision repeated = decide(suppressed.state(), 4, edge, 1, 1, 0);
        assertThat(repeated.signals()).containsExactlyInAnyOrderEntriesOf(Map.of(PERMANENT_DIVERGENCE, REPEATED, RESTORATION_FAILED, OPENED));
        Decision resolved = decide(repeated.state(), 5, edge.plusSeconds(1), 0, 1, 1);
        assertThat(resolved.signals()).containsExactlyInAnyOrderEntriesOf(Map.of(PERMANENT_DIVERGENCE, RESOLVED, ORDER_CLEANUP_FAILED, OPENED));
        assertThat(resolved.state().lastAlertAt()).doesNotContainKey(PERMANENT_DIVERGENCE);
        assertThat(decide(resolved.state(), 6, edge.plusSeconds(2), 0, 1, 1).signals()).isEmpty();
    }

    @Test
    void gapBoundaryIsContinuousAndLongGapOrRestartBaselinePreservesActiveIncidents() {
        State opened = activeState();
        Instant edge = opened.lastAcceptedLocalAt().plus(SETTINGS.continuityGap());
        assertThat(decide(opened, 3, edge, 0, 0, 0).signals()).containsEntry(PERMANENT_DIVERGENCE, RESOLVED);

        Instant afterGap = edge.plusMillis(1);
        Decision gapBaseline = decide(opened, 3, afterGap, 0, 0, 0);
        assertThat(gapBaseline.state().lastAlertAt()).isEqualTo(opened.lastAlertAt());
        assertThat(gapBaseline.state().lastAcceptedLocalAt()).isEqualTo(afterGap);
        assertThat(gapBaseline.signals()).isEmpty();

        Instant restartTime = afterGap.plusSeconds(10);
        var restart = ManualRefundAlertPolicy.evaluate(gapBaseline.state(), sample(4, restartTime, 0, 1, 0), timing(restartTime), true, SETTINGS);
        assertThat(restart.signals()).isEmpty();
        assertThat(restart.state().lastAlertAt()).isEqualTo(opened.lastAlertAt());
        assertThat(decide(restart.state(), 5, restartTime.plusSeconds(10), 0, 1, 0).signals())
            .containsExactlyInAnyOrderEntriesOf(Map.of(PERMANENT_DIVERGENCE, RESOLVED, RESTORATION_FAILED, OPENED));
    }

    @Test
    void observesFreshnessAndElapsedBoundsInclusively() {
        Instant now = START.plusSeconds(30);
        var edge = new Timing(START, now, now, Duration.ofSeconds(30).toNanos());
        Decision baseline = ManualRefundAlertPolicy.evaluate(null, sample(1, START, 0, 0, 0), edge, false, SETTINGS);
        assertThat(baseline.state()).isNotNull();
        assertThat(baseline.signals()).isEmpty();
        assertThat(decide(baseline.state(), 2, now.plusSeconds(1), 0, 0, 0).signals()).isEmpty();

        var pastBudget = new Timing(START, now, now, Duration.ofSeconds(30).toNanos() + 1);
        assertThat(ManualRefundAlertPolicy.evaluate(null, sample(1, START, 0, 0, 0), pastBudget, false, SETTINGS).state()).isNull();
        Instant staleNow = now.plusMillis(1);
        assertThat(ManualRefundAlertPolicy.evaluate(null, sample(1, START, 0, 0, 0), timing(staleNow), false, SETTINGS).state()).isNull();
    }

    @Test
    void invalidSamplesAndClockFailuresPreserveExactPriorStateWithoutSignals() {
        State prior = activeState();
        Instant now = START.plusSeconds(60);
        var stable = timing(now);
        assertIgnored(prior, null, stable);
        assertIgnored(prior, sample(2, now, 0, 0, 0), stable);
        assertIgnored(prior, sample(1, now, 0, 0, 0), stable);
        assertIgnored(prior, sample(3, prior.lastObservedAt(), 0, 0, 0), stable);
        assertIgnored(prior, sample(3, START, 0, 0, 0), stable);
        assertIgnored(prior, sample(3, now.plusSeconds(1), 0, 0, 0), stable);
        assertIgnored(prior, sample(3, now, 0, 0, 0), new Timing(now, now.minusSeconds(1), now, 0));
        assertIgnored(prior, sample(3, now, 0, 0, 0), new Timing(now, now.plusSeconds(1), now, 0));
        assertIgnored(prior, sample(3, now, 0, 0, 0), new Timing(now, now, now, -1));
        assertIgnored(prior, sample(3, now, 0, 0, 0), new Timing(START, now, now, 0));
    }

    private static void assertIgnored(State previous, ManualRefundAlertObservation sample, Timing timing) {
        Decision ignored = ManualRefundAlertPolicy.evaluate(previous, sample, timing, true, SETTINGS);
        assertThat(ignored.state()).isSameAs(previous);
        assertThat(ignored.signals()).isEmpty();
    }

    private static State activeState() {
        State baseline = decide(null, 1, START, 1, 0, 0).state();
        return decide(baseline, 2, START.plusSeconds(10), 1, 0, 0).state();
    }

    private static Decision decide(State previous, long generation, Instant now, long divergence, long restoration, long cleanup) {
        return ManualRefundAlertPolicy.evaluate(previous, sample(generation, now, divergence, restoration, cleanup), timing(now), false, SETTINGS);
    }

    private static Timing timing(Instant now) {
        return new Timing(now, now, now, 0);
    }

    private static ManualRefundAlertObservation sample(long generation, Instant instant, long divergence, long restoration, long cleanup) {
        return new ManualRefundAlertObservation(instant, generation, bucket(divergence), bucket(restoration), bucket(cleanup));
    }

    private static Bucket bucket(long count) {
        return new Bucket(count, count == 0 ? null : START);
    }
}
