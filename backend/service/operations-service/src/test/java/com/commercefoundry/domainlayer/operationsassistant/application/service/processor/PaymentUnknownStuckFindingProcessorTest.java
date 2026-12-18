package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_UNKNOWN_STUCK;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.MANUAL_REVIEW;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.SERVER_ERROR;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingFilteredWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation.Item;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingSourceWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * 결제 결과 미확정 장기 체류 탐지 규칙 (#224 P3-1 PR-C) — 수동 검토 즉시 CRITICAL, 기준 시간 경계, 순회 창, 알림 없음,
 * 원천 순회(같은 시각 몰림 정지 · 쪽 겹침 중복 제거 · 잘린 관측의 coveredUntil).
 */
class PaymentUnknownStuckFindingProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final long PAYMENT_ID = 9_007_199_254_740_993L;

    private static PaymentUnknownStuckFindingProcessor processor(Duration threshold, Duration lookback) {
        var properties = new AssistantFindingProperties(null, null, null, new AssistantFindingProperties.PaymentUnknownStuck(true, threshold, lookback), null);
        return new PaymentUnknownStuckFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static PaymentUnknownStuckFindingProcessor defaults() {
        return processor(null, null);
    }

    private static PaymentUnknownCandidate candidate(long offset, Duration startedAgo, PaymentUnknownCandidate.Reason reason) {
        return new PaymentUnknownCandidate(PAYMENT_ID + offset, NOW.minus(startedAgo), reason);
    }

    private static PaymentUnknownCandidatePage page(boolean truncated, PaymentUnknownCandidate... candidates) {
        var rows = List.of(candidates);
        return new PaymentUnknownCandidatePage(rows, rows.isEmpty() ? null : rows.getLast().approvalStartedAt(), truncated);
    }

    /** 한 쪽(잘리지 않음)을 반영한 관측. */
    private static AssistantFindingObservation observe(PaymentUnknownStuckFindingProcessor processor, PaymentUnknownCandidate... candidates) {
        var walk = processor.startWalk();
        assertThat(processor.accept(walk, page(false, candidates))).isFalse();
        return walk.observation();
    }

    @Test
    void theWindowIsNinetyDaysOfApprovalStartsEndingOneMinuteBeforeTheObservation() {
        var walk = defaults().startWalk();

        assertThat(walk.type()).isEqualTo(PAYMENT_UNKNOWN_STUCK);
        assertThat(walk.observedAt()).isEqualTo(NOW);
        // 창 끝은 기준 시간(1시간)이 아니라 시계 여유 1분만 앞당긴다 — 수동 검토는 기준 없이 바로 보이고, 기준 전 행도 커서로 읽는다.
        assertThat(walk.windowEnd()).isEqualTo(NOW.minus(Duration.ofMinutes(1)));
        assertThat(walk.windowStart()).isEqualTo(NOW.minus(Duration.ofMinutes(1)).minus(Duration.ofDays(90)));
        assertThat(walk.pageSize()).isEqualTo(50);
        assertThat(processor(null, Duration.ofDays(366)).startWalk().windowStart()).isEqualTo(NOW.minus(Duration.ofMinutes(1)).minus(Duration.ofDays(366)));
    }

    @Test
    void aManualReviewIsAnImmediateStageTwoCritical() {
        var observation = observe(defaults(), candidate(1, Duration.ofMinutes(2), MANUAL_REVIEW));

        assertThat(observation.items()).containsExactly(new Item(PAYMENT_ID + 1, NOW.minus(Duration.ofMinutes(2)), 2, Severity.CRITICAL));
    }

    @Test
    void otherReasonsBecomeAStageOneWarningExactlyAtTheThreshold() {
        var observation = observe(defaults(),
            candidate(1, Duration.ofHours(1).plusSeconds(1), TIMEOUT),
            candidate(2, Duration.ofHours(1), TIMEOUT),
            candidate(3, Duration.ofHours(1).minusNanos(1_000), TIMEOUT));

        assertThat(observation.items()).containsExactly(
            new Item(PAYMENT_ID + 1, NOW.minus(Duration.ofHours(1).plusSeconds(1)), 1, Severity.WARNING),
            new Item(PAYMENT_ID + 2, NOW.minus(Duration.ofHours(1)), 1, Severity.WARNING));
        assertThat(observation.complete()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = PaymentUnknownCandidate.Reason.class, mode = EnumSource.Mode.EXCLUDE, names = "MANUAL_REVIEW")
    void everyNonManualReasonWaitsForTheConfiguredThreshold(PaymentUnknownCandidate.Reason reason) {
        var processor = processor(Duration.ofMinutes(90), null);

        assertThat(observe(processor, candidate(1, Duration.ofMinutes(89), reason)).items()).isEmpty();
        assertThat(observe(processor, candidate(1, Duration.ofMinutes(90), reason)).items())
            .containsExactly(new Item(PAYMENT_ID + 1, NOW.minus(Duration.ofMinutes(90)), 1, Severity.WARNING));
    }

    @Test
    void anUnknownReasonCannotBeBuiltAndAMissingReasonIsRejected() {
        // 원천의 모르는 사유 문자열은 응답 검증(support)이 INVALID_RESPONSE 로 막는다 — 도메인 후보는 계약의 일곱 값만 가진다.
        assertThat(PaymentUnknownCandidate.Reason.values()).extracting(Enum::name).containsExactly(
            "TIMEOUT", "SERVER_ERROR", "ALREADY_PROCESSED", "CONTRACT", "APPROVAL_MISMATCH", "STALE_IN_PROGRESS", "MANUAL_REVIEW");
        assertThatNullPointerException().isThrownBy(() -> new PaymentUnknownCandidate(PAYMENT_ID, NOW, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new PaymentUnknownCandidate(0, NOW, TIMEOUT));
    }

    @Test
    void theCandidateNeverPrintsThePaymentId() {
        assertThat(candidate(0, Duration.ofHours(2), MANUAL_REVIEW).toString()).doesNotContain(Long.toString(PAYMENT_ID)).contains("MANUAL_REVIEW");
    }

    @Test
    void thereIsNeverAnAlert() {
        var item = new Item(PAYMENT_ID, NOW.minus(Duration.ofHours(2)), 2, Severity.CRITICAL);
        var opened = AssistantFinding.open(10L, PAYMENT_UNKNOWN_STUCK, item, NOW);
        var scan = new AssistantFindingScan(PAYMENT_UNKNOWN_STUCK, NOW, NOW, null, null, 1L);
        var withPending = new AssistantFindingRecordResult(null, scan, 1, 0, 0, 0, 0, 1, List.of(opened));

        assertThat(defaults().alert(withPending)).isEmpty();
    }

    @Test
    void aWalkOfAnotherTypeIsRejected() {
        var other = AssistantFindingFilteredWalk.start(OVERDUE_FULFILLMENT, NOW, Duration.ofMinutes(1), Duration.ofDays(1), 50, 10);

        assertThatIllegalArgumentException().isThrownBy(() -> defaults().accept(other, page(false)));
    }

    @Test
    void overlappingPagesAreDeduplicatedByPaymentIdAndNotYetDueRowsStillMoveTheCursor() {
        var source = new FakePayments(
            candidate(1, Duration.ofHours(5), TIMEOUT),
            candidate(2, Duration.ofHours(4), TIMEOUT),
            candidate(3, Duration.ofHours(4), MANUAL_REVIEW),
            candidate(4, Duration.ofMinutes(10), SERVER_ERROR),
            candidate(5, Duration.ofMinutes(5), MANUAL_REVIEW));

        var observation = source.walk(defaults(), 2);

        // 쪽 [1,2](잘림) → 4시간 전부터 [2,3] 한 시각 쪽(2 는 겹침) → 확인 조회 [4시간 전, +1µs) 끝 → [4,5]. 원천 아이디마다 처음 본 행만 남고,
        // 기준 전(10분)인 4 는 커서로만 쓰여 항목이 아니다.
        assertThat(observation.items()).extracting(Item::sourceId).containsExactly(PAYMENT_ID + 1, PAYMENT_ID + 2, PAYMENT_ID + 3, PAYMENT_ID + 5);
        assertThat(observation.complete()).isTrue();
        var end = NOW.minus(Duration.ofMinutes(1));
        var fourHoursAgo = NOW.minus(Duration.ofHours(4));
        assertThat(source.requests).containsExactly(
            new Instant[] {end.minus(Duration.ofDays(90)), end},
            new Instant[] {fourHoursAgo, end},
            new Instant[] {fourHoursAgo, fourHoursAgo.plusNanos(1_000)},
            new Instant[] {fourHoursAgo.plusNanos(1_000), end});
    }

    @Test
    void moreThanAPageAtOneInstantStopsWithNoProgressAndKeepsTheResolvedRangeBeforeIt() {
        var crowded = Duration.ofHours(3);
        var rows = new ArrayList<PaymentUnknownCandidate>();
        rows.add(candidate(0, Duration.ofHours(6), TIMEOUT));
        LongStream.rangeClosed(1, 3).forEach(offset -> rows.add(candidate(offset, crowded, TIMEOUT)));
        rows.add(candidate(9, Duration.ofHours(2), MANUAL_REVIEW));
        var source = new FakePayments(rows.toArray(PaymentUnknownCandidate[]::new));

        var observation = source.walk(defaults(), 2);

        // [0, c1] (잘림) → from = c 에서 [c1, c2] 한 시각 쪽 → 확인 조회 [c, c + 1µs) 도 잘림 → NO_PROGRESS. 그 뒤(수동 검토)는 읽지 못했다.
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.NO_PROGRESS);
        assertThat(observation.coveredUntil()).as("멈춘 시각의 묶음은 쪽 경계에서 잘렸을 수 있어 구간에 넣지 않는다").isEqualTo(NOW.minus(crowded));
        assertThat(observation.items()).extracting(Item::sourceId).containsExactly(PAYMENT_ID, PAYMENT_ID + 1, PAYMENT_ID + 2);
    }

    @Test
    void thePageCapStopsWithMaxPagesAndACoveredRangeUpToTheLastFullyReadInstant() {
        var rows = LongStream.range(0, 600).mapToObj(offset -> candidate(offset, Duration.ofHours(700 - offset), TIMEOUT))
            .toArray(PaymentUnknownCandidate[]::new);
        var source = new FakePayments(rows);

        var observation = source.walk(defaults(), PaymentUnknownStuckFindingProcessor.PAGE_SIZE);

        assertThat(source.requests).hasSize(PaymentUnknownStuckFindingProcessor.MAX_PAGES);
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        // 쪽마다 앞 쪽 마지막 한 건이 겹쳐 새로 본 결제는 50 + 49 × 9 = 491건이다. coveredUntil 은 마지막 쪽 마지막 시각(제외)이다.
        assertThat(observation.items()).hasSize(491);
        assertThat(observation.coveredUntil()).isEqualTo(rows[490].approvalStartedAt());
    }

    /** payment {@code unknown-candidates} 계약 흉내: {@code [from, cutoff)} 안을 시각 · 결제 아이디 오름차순으로 limit 개, 더 있으면 잘림. 커서 없음. */
    private static final class FakePayments {

        private final List<PaymentUnknownCandidate> rows;
        final List<Instant[]> requests = new ArrayList<>();

        FakePayments(PaymentUnknownCandidate... rows) {
            this.rows = List.of(rows);
        }

        AssistantFindingObservation walk(PaymentUnknownStuckFindingProcessor processor, int limit) {
            var walk = processor.startWalk();
            boolean more;
            do {
                more = processor.accept(walk, read(walk.nextFrom(), walk.nextCutoff(), Math.min(limit, walk.pageSize())));
            } while (more);
            return walk.observation();
        }

        PaymentUnknownCandidatePage read(Instant from, Instant cutoff, int limit) {
            requests.add(new Instant[] {from, cutoff});
            var matching = rows.stream()
                .filter(row -> !row.approvalStartedAt().isBefore(from) && row.approvalStartedAt().isBefore(cutoff))
                .sorted(Comparator.comparing(PaymentUnknownCandidate::approvalStartedAt).thenComparingLong(PaymentUnknownCandidate::paymentId))
                .toList();
            var page = matching.subList(0, Math.min(limit, matching.size()));
            return new PaymentUnknownCandidatePage(page, page.isEmpty() ? null : page.getLast().approvalStartedAt(), matching.size() > page.size());
        }
    }
}
