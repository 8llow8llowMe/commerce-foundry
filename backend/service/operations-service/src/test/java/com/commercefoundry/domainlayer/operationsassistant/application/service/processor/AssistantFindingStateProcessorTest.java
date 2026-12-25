package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingRepositoryPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Status;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 탐지 결과 저장 경계 (#224 P1-2) — upsert · 알림 억제 · 단계 상승 · 완전/잘린 스캔 · 만료 · 재개 · 늦은 관측 거부 · 원천 실패. */
class AssistantFindingStateProcessorTest {

    private static final Instant T0 = Instant.parse("2026-12-17T03:00:00Z");
    private static final Duration THRESHOLD = Duration.ofHours(48);
    private static final Duration LOOKBACK = Duration.ofDays(31);

    private final MutableClock clock = new MutableClock();
    private final InMemoryFindings store = new InMemoryFindings();
    private final AssistantFindingStateProcessor processor = new AssistantFindingStateProcessor(store, new SnowflakeIdGenerator(1, 1), clock);

    @BeforeEach
    void setUp() {
        clock.now = T0;
    }

    private static AssistantFindingObservation.Item item(long orderId, Instant occurredAt) {
        return new AssistantFindingObservation.Item(orderId, occurredAt, 1, Severity.WARNING);
    }

    /** 지금 시각에서 시작한 스캔. 창은 [관측 − 기준 − 조회 기간, 관측 − 기준). */
    private AssistantFindingObservation scan(boolean complete, AssistantFindingObservation.Item... items) {
        var observedAt = clock.now;
        var end = observedAt.minus(THRESHOLD);
        var start = end.minus(LOOKBACK);
        return complete
            ? AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, observedAt, start, end, Arrays.asList(items))
            : AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, observedAt, start, end, Arrays.asList(items), "MAX_PAGES");
    }

    private AssistantFindingRecordResult next(Duration after, boolean complete, AssistantFindingObservation.Item... items) {
        clock.now = clock.now.plus(after);
        return processor.record(scan(complete, items));
    }

    private AssistantFinding bySource(long orderId) {
        return store.rows.values().stream().filter(finding -> finding.sourceId() == orderId).findFirst().orElseThrow();
    }

    private static Instant approvedHoursAgo(Instant now, long hours) {
        return now.minus(Duration.ofHours(hours));
    }

    @Test
    void firstScanOpensEveryFindingAndReportsThemWaitingForAnAlert() {
        var result = processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49)), item(8L, approvedHoursAgo(T0, 60))));

        assertThat(result.accepted()).isTrue();
        assertThat(result.opened()).isEqualTo(2);
        assertThat(result.openCount()).isEqualTo(2);
        assertThat(result.pendingAlerts()).extracting(AssistantFinding::sourceId).containsExactlyInAnyOrder(7L, 8L);
        assertThat(result.pendingAlerts()).extracting(AssistantFinding::id).isSorted();
        assertThat(result.pendingAlerts()).allSatisfy(finding -> assertThat(finding.version()).isZero());
        assertThat(result.highestPendingSeverity()).contains(Severity.WARNING);
        assertThat(result.scan().lastScanAt()).isEqualTo(T0);
        assertThat(result.scan().lastCompleteScanAt()).isEqualTo(T0);
        assertThat(result.scan().version()).isZero();
        assertThat(bySource(7L).firstDetectedAt()).isEqualTo(T0);
    }

    @Test
    void alertedFindingSeenAgainIsNotWaitingForAnotherAlert() {
        var first = processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49))));
        clock.now = T0.plusSeconds(5);
        var scan = processor.markAlerted(OVERDUE_FULFILLMENT, first.pendingAlerts());

        assertThat(scan.lastAlertAt()).isEqualTo(T0.plusSeconds(5));
        assertThat(bySource(7L).alertedStage()).isEqualTo(1);

        var second = next(Duration.ofMinutes(10), true, item(7L, approvedHoursAgo(T0, 49)));

        assertThat(second.updated()).isEqualTo(1);
        assertThat(second.opened()).isZero();
        assertThat(second.openCount()).isEqualTo(1);
        assertThat(second.pendingAlerts()).isEmpty();
        assertThat(bySource(7L).observedCount()).isEqualTo(2);
        assertThat(bySource(7L).lastSeenAt()).isEqualTo(clock.now);
        assertThat(second.scan().lastAlertAt()).isEqualTo(T0.plusSeconds(5));
    }

    @Test
    void unalertedFindingStaysWaitingUntilMarked() {
        processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49))));

        var second = next(Duration.ofMinutes(10), true, item(7L, approvedHoursAgo(T0, 49)));

        assertThat(second.pendingAlerts()).extracting(AssistantFinding::sourceId).containsExactly(7L);
    }

    @Test
    void higherStageWaitsForAnotherAlert() {
        var first = processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49))));
        processor.markAlerted(OVERDUE_FULFILLMENT, first.pendingAlerts());

        clock.now = clock.now.plus(Duration.ofMinutes(10));
        var second = processor.record(scan(true, new AssistantFindingObservation.Item(7L, approvedHoursAgo(T0, 49), 2, Severity.CRITICAL)));

        assertThat(second.pendingAlerts()).singleElement().satisfies(finding -> {
            assertThat(finding.stage()).isEqualTo(2);
            assertThat(finding.alertedStage()).isEqualTo(1);
        });
        assertThat(second.highestPendingSeverity()).contains(Severity.CRITICAL);
    }

    @Test
    void completeScanResolvesUnseenFindingsButATruncatedScanKeepsThem() {
        processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49)), item(8L, approvedHoursAgo(T0, 50))));

        var truncated = next(Duration.ofMinutes(10), false, item(7L, approvedHoursAgo(T0, 49)));

        assertThat(truncated.resolved()).isZero();
        assertThat(truncated.openCount()).isEqualTo(2);
        assertThat(bySource(8L).status()).isEqualTo(Status.OPEN);
        assertThat(truncated.scan().incompleteReason()).isEqualTo("MAX_PAGES");
        assertThat(truncated.scan().lastCompleteScanAt()).isEqualTo(T0);

        var complete = next(Duration.ofMinutes(10), true, item(7L, approvedHoursAgo(T0, 49)));

        assertThat(complete.resolved()).isEqualTo(1);
        assertThat(complete.openCount()).isEqualTo(1);
        assertThat(bySource(8L).status()).isEqualTo(Status.RESOLVED);
        assertThat(bySource(8L).resolvedAt()).isEqualTo(clock.now);
        assertThat(complete.scan().incompleteReason()).isNull();
        assertThat(complete.scan().lastCompleteScanAt()).isEqualTo(clock.now);
    }

    @Test
    void aTruncatedScanResolvesOnlyInsideTheRangeItReadToTheEnd() {
        processor.record(scan(true, item(7L, approvedHoursAgo(T0, 60)), item(8L, approvedHoursAgo(T0, 55)), item(9L, approvedHoursAgo(T0, 50))));
        clock.now = clock.now.plus(Duration.ofMinutes(10));
        var end = clock.now.minus(THRESHOLD);
        // 잘린 순회가 55시간 전 직전까지만 끝까지 읽었다(55시간 전 묶음은 쪽 경계에서 잘렸을 수 있다). 7 · 8 · 9 모두 이번에 보이지 않았다.
        var coveredUntil = approvedHoursAgo(T0, 55);

        var truncated = processor.record(AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, clock.now, end.minus(LOOKBACK), end, coveredUntil,
            List.of(), "MAX_PAGES"));

        assertThat(truncated.resolved()).isEqualTo(1);
        assertThat(bySource(7L).status()).as("구간 안 — 끝까지 읽었는데 없다").isEqualTo(Status.RESOLVED);
        assertThat(bySource(7L).resolvedAt()).isEqualTo(clock.now);
        assertThat(bySource(8L).status()).as("구간 끝 시각 자체는 판정하지 않는다").isEqualTo(Status.OPEN);
        assertThat(bySource(9L).status()).as("구간 밖").isEqualTo(Status.OPEN);
        assertThat(truncated.openCount()).isEqualTo(2);
        assertThat(truncated.scan().incompleteReason()).isEqualTo("MAX_PAGES");
        assertThat(truncated.scan().lastCompleteScanAt()).isEqualTo(T0);
    }

    @Test
    void aCoveredRangeOutsideTheWindowOrShortOfTheEndOnACompleteScanIsRejected() {
        var end = T0.minus(THRESHOLD);
        var start = end.minus(LOOKBACK);
        assertThatThrownBy(() -> AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, T0, start, end, start.minusNanos(1_000), List.of(), "MAX_PAGES"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, T0, start, end, end.plusNanos(1_000), List.of(), "MAX_PAGES"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AssistantFindingObservation(OVERDUE_FULFILLMENT, T0, start, end, start, List.of(), null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, T0, start, end, List.of(), "MAX_PAGES").coveredUntil()).isEqualTo(start);
    }

    @Test
    void findingThatLeftTheWindowExpiresEvenOnATruncatedScan() {
        var approved = approvedHoursAgo(T0, 49);
        processor.record(scan(true, item(7L, approved)));

        // 조회 창 시작이 승인 시각을 지나도록 시계를 민다 — 더 관측할 수 없어 해소가 아니라 만료다.
        var later = next(LOOKBACK.plusHours(1), false);

        assertThat(later.expired()).isEqualTo(1);
        assertThat(later.resolved()).isZero();
        assertThat(later.openCount()).isZero();
        assertThat(bySource(7L).status()).isEqualTo(Status.EXPIRED);
    }

    @Test
    void completeScanDoesNotResolveFindingsNewerThanItsWindow() {
        processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49))));

        // 기준을 늘리면 창의 끝이 승인 시각보다 이르다 — 원천에 물어보지 않은 결과는 해소로 보지 않는다.
        clock.now = clock.now.plusSeconds(60);
        var end = clock.now.minus(Duration.ofHours(72));
        var result = processor.record(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, clock.now, end.minus(LOOKBACK), end, List.of()));

        assertThat(result.resolved()).isZero();
        assertThat(result.expired()).isZero();
        assertThat(bySource(7L).status()).isEqualTo(Status.OPEN);
    }

    @Test
    void resolvedFindingSeenAgainReopensAndWaitsForAnAlert() {
        var first = processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49))));
        processor.markAlerted(OVERDUE_FULFILLMENT, first.pendingAlerts());
        next(Duration.ofMinutes(10), true);
        var id = bySource(7L).id();

        var reopened = next(Duration.ofMinutes(10), true, item(7L, approvedHoursAgo(T0, 49)));

        assertThat(reopened.reopened()).isEqualTo(1);
        assertThat(reopened.opened()).isZero();
        assertThat(reopened.pendingAlerts()).singleElement().satisfies(finding -> {
            assertThat(finding.id()).isEqualTo(id);
            assertThat(finding.alertedStage()).isNull();
            assertThat(finding.firstDetectedAt()).isEqualTo(clock.now);
        });
        assertThat(store.rows).hasSize(1);
    }

    @Test
    void staleOrFutureObservationWritesNothing() {
        var first = processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49))));
        var rows = new HashMap<>(store.rows);
        int saves = store.saveCalls;

        clock.now = T0.plusSeconds(60);
        var end = T0.minus(THRESHOLD);
        var same = processor.record(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, T0, end.minus(LOOKBACK), end, List.of()));
        var older = processor.record(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, T0.minusSeconds(1), end.minus(LOOKBACK).minusSeconds(1),
            end.minusSeconds(1), List.of()));
        var future = processor.record(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, clock.now.plusSeconds(1), end.minus(LOOKBACK), end,
            List.of()));

        assertThat(same.rejection()).isEqualTo(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION);
        assertThat(older.rejection()).isEqualTo(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION);
        assertThat(future.rejection()).isEqualTo(AssistantFindingRecordResult.Rejection.FUTURE_OBSERVATION);
        for (var rejected : List.of(same, older, future)) {
            assertThat(rejected.accepted()).isFalse();
            assertThat(rejected.pendingAlerts()).isEmpty();
            assertThat(rejected.scan()).isEqualTo(first.scan());
        }
        assertThat(store.rows).isEqualTo(rows);
        assertThat(store.saveCalls).isEqualTo(saves);
        assertThat(store.scans.get(OVERDUE_FULFILLMENT)).isEqualTo(first.scan());
    }

    @Test
    void firstScanInTheFutureIsRejectedWithoutAScanRow() {
        var end = T0.minus(THRESHOLD);

        var result = processor.record(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, T0.plusSeconds(1), end.minus(LOOKBACK), end, List.of()));

        assertThat(result.rejection()).isEqualTo(AssistantFindingRecordResult.Rejection.FUTURE_OBSERVATION);
        assertThat(result.scan()).isNull();
        assertThat(store.scans).isEmpty();
    }

    @Test
    void sourceFailureKeepsFindingsAndRecordsTheReasonOnly() {
        processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49)), item(8L, approvedHoursAgo(T0, 50))));
        var rows = new HashMap<>(store.rows);
        clock.now = T0.plus(LOOKBACK).plus(Duration.ofHours(1));

        assertThat(processor.recordSourceFailure(OVERDUE_FULFILLMENT, clock.now, "SOURCE_UNAVAILABLE")).isTrue();

        assertThat(store.rows).isEqualTo(rows);
        var scan = store.scans.get(OVERDUE_FULFILLMENT);
        assertThat(scan.lastScanAt()).isEqualTo(clock.now);
        assertThat(scan.lastCompleteScanAt()).isEqualTo(T0);
        assertThat(scan.incompleteReason()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(processor.recordSourceFailure(OVERDUE_FULFILLMENT, clock.now, "SOURCE_UNAVAILABLE")).isFalse();
        assertThat(processor.recordSourceFailure(OVERDUE_FULFILLMENT, clock.now.plusSeconds(1), "SOURCE_UNAVAILABLE")).isFalse();
        assertThatThrownBy(() -> processor.recordSourceFailure(OVERDUE_FULFILLMENT, clock.now, "source down")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void firstScanCanBeASourceFailure() {
        assertThat(processor.recordSourceFailure(OVERDUE_FULFILLMENT, T0, "SOURCE_UNAVAILABLE")).isTrue();

        var scan = store.scans.get(OVERDUE_FULFILLMENT);
        assertThat(scan.lastCompleteScanAt()).isNull();
        assertThat(scan.incompleteReason()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(store.rows).isEmpty();
    }

    @Test
    void markAlertedRejectsStaleUnknownOrNotWaitingFindings() {
        assertThatThrownBy(() -> processor.markAlerted(OVERDUE_FULFILLMENT, List.of())).isInstanceOf(IllegalStateException.class);

        var first = processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49))));
        var pending = first.pendingAlerts().getFirst();
        assertThatThrownBy(() -> processor.markAlerted(OVERDUE_FULFILLMENT, List.of(pending, pending))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.markAlerted(OVERDUE_FULFILLMENT, List.of(AssistantFinding.open(99L, OVERDUE_FULFILLMENT,
            item(9L, approvedHoursAgo(T0, 49)), T0)))).isInstanceOf(IllegalArgumentException.class);

        processor.markAlerted(OVERDUE_FULFILLMENT, first.pendingAlerts());
        assertThatThrownBy(() -> processor.markAlerted(OVERDUE_FULFILLMENT, first.pendingAlerts())).isInstanceOf(IllegalStateException.class);
        var alerted = bySource(7L);
        assertThatThrownBy(() -> processor.markAlerted(OVERDUE_FULFILLMENT, List.of(alerted))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void emptyAlertOnlyRecordsTheAlertTime() {
        processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49))));
        clock.now = T0.plusSeconds(30);

        var scan = processor.markAlerted(OVERDUE_FULFILLMENT, List.of());

        assertThat(scan.lastAlertAt()).isEqualTo(T0.plusSeconds(30));
        assertThat(bySource(7L).alertedStage()).isNull();
    }

    @Test
    void firstScanInsertsTheScanRowBeforeAnyFindingRow() {
        // 동시 첫 스캔의 경합을 스캔 PK 하나로 모은다 — 진 쪽이 결과 행 유니크에서 기다리거나 교착하지 않게.
        processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49)), item(8L, approvedHoursAgo(T0, 60))));
        assertThat(store.writes).containsExactly("insertScan", "saveAll");

        store.writes.clear();
        next(Duration.ofMinutes(10), true, item(7L, approvedHoursAgo(T0, 49)));
        assertThat(store.writes).containsExactly("saveAll", "updateScan");
    }

    @Test
    void openSourceIdsAreReadPerTypeWithoutWriting() throws NoSuchMethodException {
        assertThat(processor.findOpenSourceIds(OVERDUE_FULFILLMENT)).isEmpty();
        processor.record(scan(true, item(7L, approvedHoursAgo(T0, 49)), item(8L, approvedHoursAgo(T0, 60))));
        next(Duration.ofMinutes(10), true, item(7L, approvedHoursAgo(T0, 49)));
        store.writes.clear();

        // 닫힌 결과(8)와 다른 종류는 빠진다.
        assertThat(processor.findOpenSourceIds(OVERDUE_FULFILLMENT)).containsExactly(7L);
        assertThat(processor.findOpenSourceIds(AssistantFindingType.PAYMENT_FAILURE_SPIKE)).isEmpty();
        assertThat(store.writes).isEmpty();
        // 저장과 달리 자기 읽기 전용 트랜잭션이다.
        var transaction = AssistantFindingStateProcessor.class.getMethod("findOpenSourceIds", AssistantFindingType.class).getAnnotation(Transactional.class);
        assertThat(transaction.readOnly()).isTrue();
        assertThat(transaction.propagation()).isEqualTo(Propagation.REQUIRED);
    }

    @Test
    void everyStorageMethodJoinsTheCallerTransaction() throws NoSuchMethodException {
        for (var method : List.of(
            AssistantFindingStateProcessor.class.getMethod("record", AssistantFindingObservation.class),
            AssistantFindingStateProcessor.class.getMethod("recordSourceFailure", AssistantFindingType.class, Instant.class, String.class),
            AssistantFindingStateProcessor.class.getMethod("markAlerted", AssistantFindingType.class, List.class))) {
            assertThat(method.getAnnotation(Transactional.class).propagation()).as(method.getName()).isEqualTo(Propagation.MANDATORY);
        }
    }

    static final class MutableClock extends Clock {
        Instant now = T0;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** 버전 비교 · 잠금 순서를 흉내 내는 저장소. 실제 JPA 동작은 영속성 계약 시험이 본다. */
    static final class InMemoryFindings implements AssistantFindingRepositoryPort {
        final Map<Long, AssistantFinding> rows = new TreeMap<>();
        final Map<AssistantFindingType, AssistantFindingScan> scans = new HashMap<>();
        boolean locked;
        int saveCalls;
        final List<String> writes = new ArrayList<>();

        @Override
        public Optional<AssistantFindingScan> findScanLocked(AssistantFindingType type) {
            locked = true;
            return Optional.ofNullable(scans.get(type));
        }

        @Override
        public AssistantFindingScan insertScan(AssistantFindingScan scan) {
            if (!locked || scan.version() != null || scans.containsKey(scan.type())) {
                throw new IllegalStateException("insert");
            }
            var saved = withVersion(scan, 0L);
            scans.put(scan.type(), saved);
            writes.add("insertScan");
            return saved;
        }

        @Override
        public AssistantFindingScan updateScanLocked(AssistantFindingScan scan) {
            var current = scans.get(scan.type());
            if (!locked || current == null || !current.version().equals(scan.version())) {
                throw new IllegalStateException("update");
            }
            var saved = withVersion(scan, scan.version() + 1);
            scans.put(scan.type(), saved);
            writes.add("updateScan");
            return saved;
        }

        @Override
        public List<AssistantFinding> findOpen(AssistantFindingType type) {
            return rows.values().stream().filter(finding -> finding.type() == type && finding.status() == Status.OPEN).toList();
        }

        @Override
        public List<AssistantFinding> findBySourceIds(AssistantFindingType type, Collection<Long> sourceIds) {
            return rows.values().stream().filter(finding -> finding.type() == type && sourceIds.contains(finding.sourceId())).toList();
        }

        @Override
        public List<AssistantFinding> saveAll(List<AssistantFinding> findings) {
            if (!locked) {
                throw new IllegalStateException("lock");
            }
            saveCalls++;
            writes.add("saveAll");
            var saved = new ArrayList<AssistantFinding>(findings.size());
            for (var finding : findings) {
                var current = rows.get(finding.id());
                if (finding.version() == null) {
                    if (current != null || rows.values().stream().anyMatch(row -> row.type() == finding.type() && row.sourceId() == finding.sourceId())) {
                        throw new IllegalStateException("unique");
                    }
                    saved.add(withVersion(finding, 0L));
                } else {
                    if (current == null || !current.version().equals(finding.version())) {
                        throw new IllegalStateException("optimistic lock");
                    }
                    saved.add(withVersion(finding, finding.version() + 1));
                }
                rows.put(finding.id(), saved.getLast());
            }
            return saved;
        }

        private static AssistantFinding withVersion(AssistantFinding finding, long version) {
            return new AssistantFinding(finding.id(), finding.type(), finding.sourceId(), finding.status(), finding.stage(), finding.severity(),
                finding.alertedStage(), finding.observedCount(), finding.occurredAt(), finding.firstDetectedAt(), finding.lastSeenAt(), finding.resolvedAt(),
                version);
        }

        private static AssistantFindingScan withVersion(AssistantFindingScan scan, long version) {
            return new AssistantFindingScan(scan.type(), scan.lastScanAt(), scan.lastCompleteScanAt(), scan.incompleteReason(), scan.lastAlertAt(), version);
        }
    }
}
