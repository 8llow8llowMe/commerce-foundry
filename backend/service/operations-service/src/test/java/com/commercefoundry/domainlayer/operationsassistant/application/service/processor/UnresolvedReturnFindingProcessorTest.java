package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.APPROVED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.REFUNDED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.REFUND_FAILED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.REQUESTED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.RESTORATION_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingFilteredWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation.Item;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 미처리 반품 탐지 규칙 (#224 P2) — 상태별 기준 · 단계 · 심각도, 순회 창, 알림 내용(건수만) · 재알림 간격. */
class UnresolvedReturnFindingProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final long CLAIM_ID = 9_007_199_254_740_993L;

    private static UnresolvedReturnFindingProcessor processor(Duration requested, Duration pending, Duration reminder) {
        var properties = new AssistantFindingProperties(null, null,
            new AssistantFindingProperties.UnresolvedReturn(true, requested, pending, Duration.ofDays(31), 50, 10, reminder));
        return new UnresolvedReturnFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static UnresolvedReturnFindingProcessor defaults() {
        return processor(null, null, null);
    }

    /** 한 쪽(잘리지 않음)을 반영한 관측. */
    private static AssistantFindingObservation observe(UnresolvedReturnFindingProcessor processor, UnresolvedReturnCandidate... candidates) {
        var walk = processor.startWalk();
        var rows = List.of(candidates);
        assertThat(processor.accept(walk, new UnresolvedReturnCandidatePage(rows, rows.isEmpty() ? null : rows.getLast().requestedAt(), false))).isFalse();
        return walk.observation();
    }

    private static UnresolvedReturnCandidate candidate(long offset, UnresolvedReturnCandidate.Status status, Duration requestedAgo, Duration approvedAgo) {
        return new UnresolvedReturnCandidate(CLAIM_ID + offset, status, NOW.minus(requestedAgo), approvedAgo == null ? null : NOW.minus(approvedAgo));
    }

    private static AssistantFinding pending(long id, int stage, Severity severity) {
        var item = new Item(CLAIM_ID + id, NOW.minus(Duration.ofHours(49)), stage, severity);
        var opened = AssistantFinding.open(id, UNRESOLVED_RETURN, item, NOW);
        return new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null,
            opened.observedCount(), opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
    }

    private static AssistantFindingRecordResult result(int openCount, Instant lastAlertAt, AssistantFinding... pending) {
        var scan = new AssistantFindingScan(UNRESOLVED_RETURN, NOW, NOW, null, lastAlertAt, 1L);
        return new AssistantFindingRecordResult(null, scan, pending.length, 0, 0, 0, 0, openCount, List.of(pending));
    }

    @Test
    void theWindowIsTheLookbackOfRequestTimesEndingOneMinuteBeforeTheObservation() {
        var walk = defaults().startWalk();

        assertThat(walk.type()).isEqualTo(UNRESOLVED_RETURN);
        assertThat(walk.observedAt()).isEqualTo(NOW);
        assertThat(walk.windowEnd()).isEqualTo(NOW.minus(Duration.ofMinutes(1)));
        assertThat(walk.windowStart()).isEqualTo(NOW.minus(Duration.ofMinutes(1)).minus(Duration.ofDays(31)));
        assertThat(walk.pageSize()).isEqualTo(50);
    }

    @Test
    void aRequestedReturnBecomesAStageOneWarningExactlyAtTheThreshold() {
        var observation = observe(defaults(),
            candidate(1, REQUESTED, Duration.ofHours(48).plusSeconds(1), null),
            candidate(2, REQUESTED, Duration.ofHours(48), null),
            candidate(3, REQUESTED, Duration.ofHours(48).minusSeconds(1), null));

        assertThat(observation.items()).containsExactly(
            new Item(CLAIM_ID + 1, NOW.minus(Duration.ofHours(48).plusSeconds(1)), 1, Severity.WARNING),
            new Item(CLAIM_ID + 2, NOW.minus(Duration.ofHours(48)), 1, Severity.WARNING));
        assertThat(observation.incompleteReason()).isNull();
    }

    @Test
    void approvedAndRefundedReturnsAreMeasuredFromApprovalAndKeepTheRequestTimeAsTheirOccurrence() {
        var observation = observe(defaults(),
            candidate(1, APPROVED, Duration.ofHours(30), Duration.ofHours(24)),
            candidate(2, APPROVED, Duration.ofHours(30), Duration.ofHours(23)),
            candidate(3, REFUNDED, Duration.ofHours(29), Duration.ofHours(25)),
            candidate(4, REFUNDED, Duration.ofHours(28), Duration.ofHours(1)));

        assertThat(observation.items()).containsExactly(
            new Item(CLAIM_ID + 1, NOW.minus(Duration.ofHours(30)), 2, Severity.WARNING),
            new Item(CLAIM_ID + 3, NOW.minus(Duration.ofHours(29)), 2, Severity.WARNING));
    }

    @Test
    void aPendingReturnWithoutAnApprovalTimeFallsBackToItsRequestTime() {
        var observation = observe(defaults(),
            candidate(1, APPROVED, Duration.ofHours(25), null),
            candidate(2, REFUNDED, Duration.ofHours(23), null));

        assertThat(observation.items()).containsExactly(new Item(CLAIM_ID + 1, NOW.minus(Duration.ofHours(25)), 2, Severity.WARNING));
    }

    @ParameterizedTest
    @EnumSource(value = UnresolvedReturnCandidate.Status.class, names = {"REFUND_FAILED", "RESTORATION_FAILED"})
    void aTerminalFailureIsAStageThreeCriticalWithoutAnyThreshold(UnresolvedReturnCandidate.Status status) {
        var observation = observe(defaults(), candidate(1, status, Duration.ofMinutes(2), Duration.ofMinutes(2)));

        assertThat(observation.items()).containsExactly(new Item(CLAIM_ID + 1, NOW.minus(Duration.ofMinutes(2)), 3, Severity.CRITICAL));
    }

    @Test
    void customThresholdsMoveTheBoundaries() {
        var observation = observe(processor(Duration.ofMinutes(90), Duration.ofMinutes(30), null),
            candidate(2, APPROVED, Duration.ofHours(2), Duration.ofMinutes(29)),
            candidate(3, REFUNDED, Duration.ofHours(2).minusSeconds(1), Duration.ofMinutes(30)),
            candidate(1, REQUESTED, Duration.ofMinutes(90), null));

        assertThat(observation.items()).extracting(Item::sourceId).containsExactlyInAnyOrder(CLAIM_ID + 1, CLAIM_ID + 3);
    }

    @Test
    void aWalkOfAnotherTypeIsRejected() {
        var other = AssistantFindingFilteredWalk.start(OVERDUE_FULFILLMENT, NOW, Duration.ofHours(48), Duration.ofDays(1), 50, 10);
        var empty = new UnresolvedReturnCandidatePage(List.of(), null, false);

        assertThatIllegalArgumentException().isThrownBy(() -> defaults().accept(other, empty));
    }

    @Test
    void newFindingsAreAnnouncedByCountOnlyWithAFixedClaimsLink() {
        var first = pending(10L, 1, Severity.WARNING);
        var second = pending(11L, 2, Severity.WARNING);

        var alert = defaults().alert(result(2, null, first, second)).orElseThrow();

        assertThat(alert.kind()).isEqualTo(NotificationKind.ANOMALY);
        assertThat(alert.severity()).isEqualTo(NotificationSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("접수 후 48시간 · 승인 후 24시간이 지나도록 끝나지 않은 반품 2건을 새로 확인했습니다. 반품 클레임을 확인해 주세요.");
        assertThat(alert.linkPath()).isEqualTo("/admin/claims?type=RETURN");
        assertThat(alert.sourceType()).isEqualTo("ASSISTANT_UNRESOLVED_RETURN");
        assertThat(alert.alerted()).containsExactly(first, second);
        assertThat(alert.title() + alert.linkPath()).doesNotContain(Long.toString(CLAIM_ID + 10L), Long.toString(CLAIM_ID + 11L));
        assertThat(processor(Duration.ofMinutes(90), Duration.ofHours(12), null).alert(result(1, null, first)).orElseThrow().title())
            .startsWith("접수 후 90분 · 승인 후 12시간이");
    }

    @Test
    void aPendingFailureMakesTheAlertCriticalAndCountsTheFailures() {
        var alert = defaults().alert(result(3, null, pending(10L, 1, Severity.WARNING), pending(11L, 3, Severity.CRITICAL), pending(12L, 3, Severity.CRITICAL)))
            .orElseThrow();

        assertThat(alert.severity()).isEqualTo(NotificationSeverity.CRITICAL);
        assertThat(alert.title()).isEqualTo("끝나지 않았거나 환불 · 재고 복원에 실패한 반품 3건(실패 2건)을 새로 확인했습니다. 반품 클레임을 확인해 주세요.");
        assertThat(alert.title()).doesNotContain(Long.toString(CLAIM_ID + 11L));
    }

    @Test
    void nothingIsSentForARejectedScanOrWhenNothingIsPendingAndRemindersAreOff() {
        var processor = defaults();

        assertThat(processor.alert(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null))).isEmpty();
        assertThat(processor.alert(result(3, NOW.minus(Duration.ofDays(30))))).isEmpty();
    }

    @Test
    void remindersRepeatTheRemainingCountOnlyAfterTheInterval() {
        var processor = processor(null, null, Duration.ofHours(6));

        assertThat(processor.alert(result(3, NOW.minus(Duration.ofHours(5))))).isEmpty();
        assertThat(processor.alert(result(0, NOW.minus(Duration.ofHours(7))))).isEmpty();
        var reminder = processor.alert(result(3, NOW.minus(Duration.ofHours(6)))).orElseThrow();
        assertThat(reminder.severity()).isEqualTo(NotificationSeverity.WARNING);
        assertThat(reminder.title()).isEqualTo("끝나지 않은 반품 3건이 아직 남아 있습니다. 반품 클레임을 확인해 주세요.");
        assertThat(reminder.alerted()).isEmpty();
        assertThat(reminder.linkPath()).isEqualTo("/admin/claims?type=RETURN");
    }

    @Test
    void theDetectorFollowsItsOwnFlag() {
        var off = new UnresolvedReturnFindingProcessor(new AssistantFindingProperties(null, null, null), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(off.enabled()).isFalse();
        assertThat(defaults().enabled()).isTrue();
    }
}
