package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_UNKNOWN_STUCK;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.MANUAL_REVIEW;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.SERVER_ERROR;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation.Item;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingSourceWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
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
 * 원천 순회(같은 시각 연속 조회 · 시각이 바뀐 결제의 첫 관측 우선 · 잘린 관측의 coveredUntil).
 */
class PaymentUnknownStuckFindingProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final long PAYMENT_ID = 9_007_199_254_740_993L;

    private static PaymentUnknownStuckFindingProcessor processor(Duration threshold, Duration lookback) {
        var properties = new AssistantFindingProperties(null, null, null, new AssistantFindingProperties.PaymentUnknownStuck(true, threshold, lookback), null, null, null, null);
        return new PaymentUnknownStuckFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static PaymentUnknownStuckFindingProcessor defaults() {
        return processor(null, null);
    }

    private static PaymentUnknownCandidate candidate(long offset, Duration startedAgo, PaymentUnknownCandidate.Reason reason) {
        return new PaymentUnknownCandidate(PAYMENT_ID + offset, NOW.minus(startedAgo), reason);
    }

    private static PaymentUnknownCandidatePage page(boolean truncated, PaymentUnknownCandidate... candidates) {
        return new PaymentUnknownCandidatePage(List.of(candidates), truncated);
    }

    /** 한 쪽(잘리지 않음)을 반영한 관측. */
    private static AssistantFindingObservation observe(PaymentUnknownStuckFindingProcessor processor, PaymentUnknownCandidate... candidates) {
        var walk = processor.startWalk();
        assertThat(walk.accept(page(false, candidates))).isFalse();
        return processor.observation(walk);
    }

    @Test
    void theWindowIsNinetyDaysOfApprovalStartsEndingOneMinuteBeforeTheObservation() {
        var walk = defaults().startWalk();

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
    void aPageThatRepeatsTheRequestedCursorIsRejectedWithoutAdvancingTheWalk() {
        var walk = defaults().startWalk();
        var rows = LongStream.rangeClosed(1, 50).mapToObj(offset -> candidate(offset, Duration.ofHours(3), TIMEOUT))
            .toArray(PaymentUnknownCandidate[]::new);
        assertThat(walk.accept(page(true, rows))).isTrue();
        var after = walk.after();

        assertThatIllegalArgumentException().isThrownBy(() -> walk.accept(page(true, rows)));
        assertThat(walk.after()).isEqualTo(after);
        assertThat(walk.pages()).isEqualTo(1);
    }

    @Test
    void anIdThatMovesIntoALaterPageKeepsItsFirstObservationAndNotYetDueRowsMoveTheCursor() {
        var waiting = Duration.ofMinutes(10);
        var rows = new ArrayList<PaymentUnknownCandidate>();
        rows.add(candidate(0, Duration.ofHours(5), TIMEOUT));
        LongStream.rangeClosed(1, 49).forEach(offset -> rows.add(candidate(offset, waiting, SERVER_ERROR)));
        rows.add(candidate(1, Duration.ofMinutes(5), MANUAL_REVIEW));
        rows.add(candidate(50, Duration.ofMinutes(5), MANUAL_REVIEW));
        var source = new FakePayments(rows.toArray(PaymentUnknownCandidate[]::new));

        var observation = source.walk(defaults());

        assertThat(observation.items()).extracting(Item::sourceId).containsExactly(PAYMENT_ID, PAYMENT_ID + 50);
        assertThat(observation.complete()).isTrue();
        var end = NOW.minus(Duration.ofMinutes(1));
        assertThat(source.requests).containsExactly(
            new Request(end.minus(Duration.ofDays(90)), end, null),
            new Request(end.minus(Duration.ofDays(90)), end, new Cursor(NOW.minus(waiting), PAYMENT_ID + 49)));
    }

    @Test
    void moreThanAPageAtOneInstantContinuesAndCoversTheWholeWindow() {
        var crowded = Duration.ofHours(3);
        var rows = new ArrayList<PaymentUnknownCandidate>();
        LongStream.rangeClosed(1, 51).forEach(offset -> rows.add(candidate(offset, crowded, TIMEOUT)));
        rows.add(candidate(0, Duration.ofHours(2), MANUAL_REVIEW));
        var source = new FakePayments(rows.toArray(PaymentUnknownCandidate[]::new));

        var observation = source.walk(defaults());

        assertThat(source.requests).hasSize(2);
        assertThat(observation.complete()).isTrue();
        assertThat(observation.coveredUntil()).isEqualTo(observation.windowEnd());
        assertThat(observation.items()).hasSize(52);
        assertThat(observation.items().getLast().sourceId()).isEqualTo(PAYMENT_ID);
    }

    @Test
    void thePageCapStopsWithMaxPagesAndACoveredRangeUpToTheLastFullyReadInstant() {
        var rows = LongStream.range(0, 600).mapToObj(offset -> candidate(offset, Duration.ofHours(700 - offset), TIMEOUT))
            .toArray(PaymentUnknownCandidate[]::new);
        var source = new FakePayments(rows);

        var observation = source.walk(defaults());

        assertThat(source.requests).hasSize(PaymentUnknownStuckFindingProcessor.MAX_PAGES);
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        assertThat(observation.items()).hasSize(500);
        assertThat(observation.coveredUntil()).isEqualTo(rows[499].approvalStartedAt());
    }

    /** payment {@code unknown-candidates} 계약 흉내: 고정 창에서 커서보다 뒤의 행을 시각 · 결제 아이디 오름차순으로 읽는다. */
    private static final class FakePayments {

        private final List<PaymentUnknownCandidate> rows;
        final List<Request> requests = new ArrayList<>();

        FakePayments(PaymentUnknownCandidate... rows) {
            this.rows = List.of(rows);
        }

        AssistantFindingObservation walk(PaymentUnknownStuckFindingProcessor processor) {
            var walk = processor.startWalk();
            boolean more;
            do {
                more = walk.accept(read(walk.windowStart(), walk.windowEnd(), walk.pageSize(), walk.after()));
            } while (more);
            return processor.observation(walk);
        }

        PaymentUnknownCandidatePage read(Instant from, Instant cutoff, int limit, Cursor after) {
            requests.add(new Request(from, cutoff, after));
            var matching = rows.stream()
                .filter(row -> !row.approvalStartedAt().isBefore(from) && row.approvalStartedAt().isBefore(cutoff))
                .filter(row -> after == null || row.cursor().isAfter(after))
                .sorted(Comparator.comparing(PaymentUnknownCandidate::approvalStartedAt).thenComparingLong(PaymentUnknownCandidate::paymentId))
                .toList();
            var page = matching.subList(0, Math.min(limit, matching.size()));
            return new PaymentUnknownCandidatePage(page, matching.size() > page.size());
        }
    }

    private record Request(Instant from, Instant cutoff, Cursor after) {
    }
}
