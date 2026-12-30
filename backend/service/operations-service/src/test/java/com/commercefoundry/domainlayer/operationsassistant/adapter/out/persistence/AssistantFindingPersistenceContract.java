package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingEntity;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingRepository;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingScanRepository;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingRepositoryPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingStateProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** H2 와 PostgreSQL 이 같은 실제 저장 경계(Processor → Adapter → Entity)의 기능 · 원자성 계약을 실행한다 (#224 P1-2). */
abstract class AssistantFindingPersistenceContract {
    static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    static final Duration THRESHOLD = Duration.ofHours(48);
    static final Duration LOOKBACK = Duration.ofDays(31);

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired AssistantFindingRepositoryPort port;
    @Autowired AssistantFindingQueryPort queries;
    @Autowired AssistantFindingStateProcessor processor;
    @Autowired AssistantFindingScanRepository scans;
    @Autowired SampleClock clock;

    @BeforeEach
    void clear() {
        jdbc.update("delete from operations.assistant_finding");
        jdbc.update("delete from operations.assistant_finding_scan");
        clock.now = NOW;
        clock.onInstant = null;
    }

    TransactionTemplate transaction() {
        return new TransactionTemplate(transactionManager);
    }

    <T> T inTransaction(Supplier<T> work) {
        return transaction().execute(status -> work.get());
    }

    static AssistantFindingObservation.Item item(long orderId, long hoursAgo, int stage) {
        return new AssistantFindingObservation.Item(orderId, NOW.minus(Duration.ofHours(hoursAgo)), stage, stage > 1 ? Severity.CRITICAL : Severity.WARNING);
    }

    /** 지금 시각에서 시작한 스캔. 창은 [관측 − 기준 − 조회 기간, 관측 − 기준). */
    AssistantFindingObservation scan(boolean complete, AssistantFindingObservation.Item... items) {
        var end = clock.now.minus(THRESHOLD);
        var start = end.minus(LOOKBACK);
        return complete
            ? AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, clock.now, start, end, Arrays.asList(items))
            : AssistantFindingObservation.incomplete(OVERDUE_FULFILLMENT, clock.now, start, end, Arrays.asList(items), "MAX_PAGES");
    }

    AssistantFindingRecordResult record(AssistantFindingObservation observation) {
        return inTransaction(() -> processor.record(observation));
    }

    AssistantFindingRecordResult next(Duration after, boolean complete, AssistantFindingObservation.Item... items) {
        clock.now = clock.now.plus(after);
        return record(scan(complete, items));
    }

    List<Map<String, Object>> findingRows() {
        return jdbc.queryForList("select * from operations.assistant_finding order by source_id");
    }

    Map<Long, String> statusBySource() {
        var result = new TreeMap<Long, String>();
        jdbc.queryForList("select source_id, status from operations.assistant_finding").forEach(row ->
            result.put(((Number) row.get("source_id")).longValue(), (String) row.get("status")));
        return result;
    }

    Map<String, Object> scanRow() {
        return jdbc.queryForMap("select * from operations.assistant_finding_scan where type = 'OVERDUE_FULFILLMENT'");
    }

    @Test
    void firstScanInsertsOpenFindingsAndTheScanRowInOneTransaction() {
        var result = record(scan(true, item(7L, 49, 1), item(8L, 80, 2)));

        assertThat(result.opened()).isEqualTo(2);
        assertThat(result.pendingAlerts()).extracting(AssistantFinding::sourceId).containsExactlyInAnyOrder(7L, 8L);
        assertThat(result.pendingAlerts()).allSatisfy(finding -> assertThat(finding.version()).isZero());
        var rows = findingRows();
        assertThat(rows).hasSize(2);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("type")).isEqualTo("OVERDUE_FULFILLMENT");
            assertThat(row.get("status")).isEqualTo("OPEN");
            assertThat(row.get("alerted_stage")).isNull();
            assertThat(((Number) row.get("observed_count")).intValue()).isEqualTo(1);
            assertThat(row.get("resolved_at")).isNull();
            assertThat(row.get("created_at")).isNotNull();
        });
        assertThat(((Number) rows.get(1).get("stage")).intValue()).isEqualTo(2);
        assertThat(rows.get(1).get("severity")).isEqualTo("CRITICAL");
        var scan = scanRow();
        assertThat(scan.get("incomplete_reason")).isNull();
        assertThat(scan.get("last_alert_at")).isNull();
        assertThat(inTransaction(() -> port.findScanLocked(OVERDUE_FULFILLMENT)).orElseThrow())
            .isEqualTo(new AssistantFindingScan(OVERDUE_FULFILLMENT, NOW, NOW, null, null, 0L));
    }

    @Test
    void alertedFindingsStayQuietUntilTheirStageRises() {
        var first = record(scan(true, item(7L, 49, 1), item(8L, 60, 1)));
        var marked = inTransaction(() -> processor.markAlerted(OVERDUE_FULFILLMENT, first.pendingAlerts()));
        assertThat(marked.lastAlertAt()).isEqualTo(NOW);

        var quiet = next(Duration.ofMinutes(10), true, item(7L, 49, 1), item(8L, 60, 1));
        assertThat(quiet.updated()).isEqualTo(2);
        assertThat(quiet.pendingAlerts()).isEmpty();

        var raised = next(Duration.ofMinutes(10), true, item(7L, 49, 1), item(8L, 60, 2));
        assertThat(raised.pendingAlerts()).extracting(AssistantFinding::sourceId).containsExactly(8L);
        var rows = findingRows();
        assertThat(rows).extracting(row -> ((Number) row.get("alerted_stage")).intValue()).containsExactly(1, 1);
        assertThat(rows).extracting(row -> ((Number) row.get("observed_count")).intValue()).containsExactly(3, 3);
        assertThat(((Number) scanRow().get("version")).longValue()).isEqualTo(3L);
    }

    @Test
    void completeScanResolvesTruncatedScanKeepsAndAnythingBeforeTheWindowExpires() {
        record(scan(true, item(7L, 49, 1), item(8L, 60, 1), item(9L, 70, 1)));

        var truncated = next(Duration.ofMinutes(10), false, item(7L, 49, 1));
        assertThat(truncated.resolved()).isZero();
        assertThat(statusBySource()).isEqualTo(Map.of(7L, "OPEN", 8L, "OPEN", 9L, "OPEN"));
        assertThat(scanRow().get("incomplete_reason")).isEqualTo("MAX_PAGES");

        var complete = next(Duration.ofMinutes(10), true, item(7L, 49, 1));
        assertThat(complete.resolved()).isEqualTo(2);
        assertThat(statusBySource()).containsEntry(8L, "RESOLVED").containsEntry(9L, "RESOLVED").containsEntry(7L, "OPEN");
        assertThat(scanRow().get("incomplete_reason")).isNull();

        // 창 시작이 7 의 기준 시각을 지나가면 잘린 스캔이어도 만료로 닫는다 — 더는 관측할 수 없다.
        var expired = next(LOOKBACK, false);
        assertThat(expired.expired()).isEqualTo(1);
        var row = findingRows().getFirst();
        assertThat(row.get("status")).isEqualTo("EXPIRED");
        assertThat(row.get("resolved_at")).isNotNull();
    }

    @Test
    void reappearanceReopensTheSameRowAsANewEpisode() {
        var first = record(scan(true, item(7L, 49, 1)));
        inTransaction(() -> processor.markAlerted(OVERDUE_FULFILLMENT, first.pendingAlerts()));
        next(Duration.ofMinutes(10), true);
        assertThat(statusBySource()).containsEntry(7L, "RESOLVED");

        var again = next(Duration.ofMinutes(10), true, item(7L, 49, 1));

        assertThat(again.reopened()).isEqualTo(1);
        assertThat(again.pendingAlerts()).extracting(AssistantFinding::id).containsExactly(first.pendingAlerts().getFirst().id());
        var row = findingRows().getFirst();
        assertThat(row.get("status")).isEqualTo("OPEN");
        assertThat(row.get("alerted_stage")).isNull();
        assertThat(row.get("resolved_at")).isNull();
        assertThat(((Number) row.get("observed_count")).intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding", Long.class)).isOne();
    }

    @Test
    void staleAlertListRollsBackTheWholeTransaction() {
        var first = record(scan(true, item(7L, 49, 1)));
        next(Duration.ofMinutes(10), true, item(7L, 49, 2));
        var before = findingRows();
        var scanBefore = scanRow();

        // 다른 스캔이 버전을 올린 뒤의 오래된 알림 대기 목록 — 표시하지 않고 스캔 행의 알림 시각까지 롤백한다.
        // 이 slice 의 저장소는 예외 변환 없이 만든다 — 운영 저장소 프록시는 같은 실패를 ObjectOptimisticLockingFailureException 으로 바꾼다.
        assertThatThrownBy(() -> inTransaction(() -> processor.markAlerted(OVERDUE_FULFILLMENT, first.pendingAlerts())))
            .isInstanceOfAny(ObjectOptimisticLockingFailureException.class, OptimisticLockException.class);

        assertThat(findingRows()).isEqualTo(before);
        assertThat(scanRow()).isEqualTo(scanBefore);
    }

    @Test
    void staleOrFutureObservationWritesNothing() {
        record(scan(true, item(7L, 49, 1)));
        var before = findingRows();
        var scanBefore = scanRow();

        var stale = record(scan(true));
        clock.now = NOW.plusSeconds(30);
        var future = record(AssistantFindingObservation.complete(OVERDUE_FULFILLMENT, NOW.plusSeconds(60), NOW.minus(LOOKBACK), NOW, List.of()));

        assertThat(stale.rejection()).isEqualTo(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION);
        assertThat(future.rejection()).isEqualTo(AssistantFindingRecordResult.Rejection.FUTURE_OBSERVATION);
        assertThat(findingRows()).isEqualTo(before);
        assertThat(scanRow()).isEqualTo(scanBefore);
    }

    @Test
    void sourceFailureOnlyTouchesTheScanRow() {
        record(scan(true, item(7L, 49, 1)));
        var before = findingRows();
        clock.now = NOW.plusSeconds(60);

        assertThat(inTransaction(() -> processor.recordSourceFailure(OVERDUE_FULFILLMENT, clock.now, "SOURCE_UNAVAILABLE"))).isTrue();

        assertThat(findingRows()).isEqualTo(before);
        var scan = inTransaction(() -> port.findScanLocked(OVERDUE_FULFILLMENT)).orElseThrow();
        assertThat(scan.incompleteReason()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(scan.lastScanAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(scan.lastCompleteScanAt()).isEqualTo(NOW);
    }

    @Test
    void moreThanOneChunkOfFindingsIsLoadedAndSavedInBulk() {
        var items = LongStream.rangeClosed(1, AssistantFindingRepositoryAdapter.CHUNK + 1).mapToObj(id -> item(id, 49, 1))
            .toArray(AssistantFindingObservation.Item[]::new);
        assertThat(record(scan(true, items)).opened()).isEqualTo(AssistantFindingRepositoryAdapter.CHUNK + 1);

        assertThat(next(Duration.ofMinutes(10), true).resolved()).isEqualTo(AssistantFindingRepositoryAdapter.CHUNK + 1);
        var reopened = next(Duration.ofMinutes(10), true, items);

        assertThat(reopened.reopened()).isEqualTo(AssistantFindingRepositoryAdapter.CHUNK + 1);
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where status = 'OPEN'", Long.class))
            .isEqualTo(AssistantFindingRepositoryAdapter.CHUNK + 1L);
    }

    @Test
    void firstScanRecordAndMarkAlertedCommitTogetherInOneTransaction() {
        // 첫 스캔이 스캔 행을 INSERT · flush 한 뒤에도 같은 트랜잭션의 표시가 그 행을 잠근 것으로 받아야 한다(Hibernate 는 잠금 모드를 WRITE 로 바꾼다).
        var marked = inTransaction(() -> {
            var result = processor.record(scan(true, item(7L, 49, 1), item(8L, 60, 2)));
            return processor.markAlerted(OVERDUE_FULFILLMENT, result.pendingAlerts());
        });

        assertThat(marked.lastAlertAt()).isEqualTo(NOW);
        assertThat(findingRows()).extracting(row -> ((Number) row.get("alerted_stage")).intValue()).containsExactly(1, 2);
        var scan = scanRow();
        assertThat(scan.get("last_alert_at")).isNotNull();
        assertThat(((Number) scan.get("version")).longValue()).isEqualTo(1L);
    }

    @Test
    void laterScanRecordAndMarkAlertedCommitTogetherInOneTransaction() {
        record(scan(true, item(7L, 49, 1)));
        clock.now = NOW.plus(Duration.ofMinutes(10));

        // 이후 스캔은 잠근 스캔 행을 UPDATE · flush 한다 — 같은 트랜잭션의 표시가 다시 잠가도 그 행을 받아야 한다.
        var marked = inTransaction(() -> {
            var result = processor.record(scan(true, item(7L, 49, 1), item(8L, 60, 1)));
            return processor.markAlerted(OVERDUE_FULFILLMENT, result.pendingAlerts());
        });

        assertThat(marked.lastAlertAt()).isEqualTo(clock.now);
        assertThat(marked.lastScanAt()).isEqualTo(clock.now);
        assertThat(findingRows()).extracting(row -> ((Number) row.get("alerted_stage")).intValue()).containsExactly(1, 1);
        assertThat(((Number) scanRow().get("version")).longValue()).isEqualTo(2L);
    }

    @Test
    void scanUpdateRequiresTheLockTakenInTheSameTransaction() {
        record(scan(true));
        var scan = inTransaction(() -> port.findScanLocked(OVERDUE_FULFILLMENT)).orElseThrow();

        assertThatThrownBy(() -> inTransaction(() -> port.updateScanLocked(scan.alerted(NOW))))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> inTransaction(() -> port.insertScan(scan)))
            .isInstanceOf(IllegalArgumentException.class);
        // 잠금 없이 읽은 행(NONE · READ)은 같은 트랜잭션이어도 잠금 증거가 아니다.
        assertThatThrownBy(() -> inTransaction(() -> {
            assertThat(scans.findById(OVERDUE_FULFILLMENT.name())).isPresent();
            return port.updateScanLocked(scan.alerted(NOW));
        })).isInstanceOf(IllegalStateException.class);
        assertThat(scanRow().get("last_alert_at")).isNull();
    }

    @Test
    void updatingAFindingKeepsItsCreationTime() {
        record(scan(true, item(7L, 49, 1)));
        var createdAt = findingRows().getFirst().get("created_at");
        var scanCreatedAt = scanRow().get("created_at");

        next(Duration.ofMinutes(10), true, item(7L, 49, 2));
        next(Duration.ofMinutes(10), true);

        var row = findingRows().getFirst();
        assertThat(row.get("status")).isEqualTo("RESOLVED");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(2L);
        assertThat(row.get("created_at")).isEqualTo(createdAt);
        assertThat(scanRow().get("created_at")).isEqualTo(scanCreatedAt);
    }

    @Test
    void scanStateCheckRejectsACompleteScanWithoutItsTime() {
        record(scan(true));

        // 완전 스캔(사유 없음)인데 last_complete_scan_at 이 null 이면 거절한다 — 비교가 NULL 로 CHECK 를 통과하지 않게.
        for (String update : List.of("update operations.assistant_finding_scan set last_complete_scan_at = null",
            "update operations.assistant_finding_scan set incomplete_reason = 'MAX_PAGES'")) {
            assertThatThrownBy(() -> transaction().executeWithoutResult(status -> jdbc.update(update)))
                .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(scanRow().get("last_complete_scan_at")).isNotNull();
    }

    @Test
    void storageBoundaryRequiresTheCallersTransaction() {
        assertThatThrownBy(() -> processor.record(scan(true))).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> processor.markAlerted(OVERDUE_FULFILLMENT, List.of())).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> port.findOpen(OVERDUE_FULFILLMENT)).isInstanceOf(IllegalTransactionStateException.class);
        assertThat(findingRows()).isEmpty();
    }

    @Test
    void adminPageReadsOnlyTheStatusAndTypesNewestFirstWithTheTotalBeforePaging() {
        inTransaction(() -> port.saveAll(List.of(
            opened(101L, OVERDUE_FULFILLMENT, 7L), opened(205L, UNRESOLVED_RETURN, 8L), opened(103L, OVERDUE_FULFILLMENT, 9L),
            opened(204L, UNRESOLVED_RETURN, 10L), opened(102L, OVERDUE_FULFILLMENT, 11L).resolve(NOW), opened(150L, OVERDUE_FULFILLMENT, 12L).expire(NOW))));
        // 다른 버전이 남긴 모르는 종류의 OPEN 행 — 종류 조건 밖이라 읽지 않는다(읽으면 도메인 변환이 실패한다).
        jdbc.update("insert into operations.assistant_finding (id, type, source_id, status, stage, severity, observed_count, occurred_at, first_detected_at,"
            + " last_seen_at, version, created_at, updated_at) select 999, 'FUTURE_KIND', 13, status, stage, severity, observed_count, occurred_at,"
            + " first_detected_at, last_seen_at, 0, created_at, updated_at from operations.assistant_finding where id = 101");
        var both = EnumSet.of(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN);

        var first = page(AssistantFinding.Status.OPEN, both, 0, 3);
        assertThat(first.getContent()).extracting(AssistantFinding::id).containsExactly(205L, 204L, 103L);
        assertThat(first.getTotalElements()).isEqualTo(4);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(page(AssistantFinding.Status.OPEN, both, 1, 3).getContent()).extracting(AssistantFinding::id).containsExactly(101L);
        var beyond = page(AssistantFinding.Status.OPEN, both, 5, 3);
        assertThat(beyond.getContent()).isEmpty();
        assertThat(beyond.getTotalElements()).isEqualTo(4);

        assertThat(page(AssistantFinding.Status.OPEN, EnumSet.of(OVERDUE_FULFILLMENT), 0, 20).getContent()).extracting(AssistantFinding::id)
            .containsExactly(103L, 101L);
        assertThat(page(AssistantFinding.Status.OPEN, EnumSet.of(UNRESOLVED_RETURN), 0, 20).getContent())
            .allSatisfy(finding -> assertThat(finding.type()).isEqualTo(UNRESOLVED_RETURN)).hasSize(2);
        assertThat(page(AssistantFinding.Status.RESOLVED, both, 0, 20).getContent()).singleElement().satisfies(finding -> {
            assertThat(finding.id()).isEqualTo(102L);
            assertThat(finding.resolvedAt()).isEqualTo(NOW);
        });
        assertThat(page(AssistantFinding.Status.EXPIRED, EnumSet.of(OVERDUE_FULFILLMENT), 0, 20).getContent()).extracting(AssistantFinding::id)
            .containsExactly(150L);
        assertThat(page(AssistantFinding.Status.EXPIRED, EnumSet.of(UNRESOLVED_RETURN), 0, 20).getTotalElements()).isZero();
        var none = page(AssistantFinding.Status.OPEN, EnumSet.noneOf(AssistantFindingType.class), 0, 20);
        assertThat(none.getContent()).isEmpty();
        assertThat(none.getTotalElements()).isZero();
    }

    /**
     * 목록 정렬은 탐지 결과 행 생성순(아이디 내림차순)이다 — 닫혔다가 다시 열린 결과는 회차 첫 탐지 시각이 새로 찍혀도 원래 자리에 남는다.
     * 화면은 firstDetectedAt 을 함께 보여 준다(api-design-guide §7-6). 이 순서를 바꾸려면 정렬 키 · 인덱스 DDL 을 함께 정한다.
     */
    @Test
    void adminPageKeepsAReopenedFindingAtItsOriginalRowPosition() {
        record(scan(true, item(7L, 49, 1)));
        next(Duration.ofMinutes(10), true, item(7L, 49, 1), item(8L, 49, 1));
        long older = jdbc.queryForObject("select id from operations.assistant_finding where source_id = 7", Long.class);
        long newer = jdbc.queryForObject("select id from operations.assistant_finding where source_id = 8", Long.class);
        assertThat(newer).isGreaterThan(older);
        next(Duration.ofMinutes(10), true, item(8L, 49, 1));
        assertThat(statusBySource()).containsEntry(7L, "RESOLVED").containsEntry(8L, "OPEN");

        var reopened = next(Duration.ofMinutes(10), true, item(7L, 49, 1), item(8L, 49, 1));
        assertThat(reopened.reopened()).isOne();

        var open = page(AssistantFinding.Status.OPEN, EnumSet.of(OVERDUE_FULFILLMENT), 0, 20).getContent();
        assertThat(open).extracting(AssistantFinding::id).containsExactly(newer, older);
        assertThat(open.get(1).firstDetectedAt()).as("다시 열린 회차의 첫 탐지 시각이 더 늦어도 뒤에 남는다").isAfter(open.get(0).firstDetectedAt());
    }

    @Test
    void openCountsGroupOnlyTheTypesOpenFindingsBySeverity() {
        var critical = AssistantFinding.open(203L, OVERDUE_FULFILLMENT, item(13L, 80, 2), NOW);
        inTransaction(() -> port.saveAll(List.of(
            opened(201L, OVERDUE_FULFILLMENT, 11L), opened(202L, OVERDUE_FULFILLMENT, 12L), critical, opened(204L, UNRESOLVED_RETURN, 14L),
            opened(205L, OVERDUE_FULFILLMENT, 15L).resolve(NOW), AssistantFinding.open(206L, OVERDUE_FULFILLMENT, item(16L, 80, 2), NOW).expire(NOW),
            informed(207L, 17L), informed(208L, 18L), informed(209L, 19L))));

        assertThat(inTransaction(() -> queries.countOpen(OVERDUE_FULFILLMENT))).isEqualTo(new AssistantFindingOpenCounts(3, 2, 1));
        assertThat(inTransaction(() -> queries.countOpen(UNRESOLVED_RETURN))).isEqualTo(new AssistantFindingOpenCounts(0, 1, 0));
        assertThat(inTransaction(() -> queries.countOpen(AssistantFindingType.HIGH_VALUE_ORDER)).total()).isZero();
    }

    @Test
    void theScanStateIsReadForOneType() {
        assertThat(inTransaction(() -> queries.findScan(OVERDUE_FULFILLMENT))).as("스캔 전에는 행이 없다").isEmpty();

        record(scan(false, item(7L, 49, 1)));
        assertThat(inTransaction(() -> queries.findScan(OVERDUE_FULFILLMENT)))
            .contains(new AssistantFindingScan(OVERDUE_FULFILLMENT, NOW, null, "MAX_PAGES", null, 0L));
        assertThat(inTransaction(() -> queries.findScan(UNRESOLVED_RETURN))).isEmpty();

        next(Duration.ofMinutes(10), true, item(7L, 49, 1));
        assertThat(inTransaction(() -> queries.findScan(OVERDUE_FULFILLMENT))).get()
            .extracting(AssistantFindingScan::lastCompleteScanAt, AssistantFindingScan::incompleteReason).containsExactly(clock.now, null);
    }

    private Page<AssistantFinding> page(AssistantFinding.Status status, EnumSet<AssistantFindingType> types, int page, int size) {
        return inTransaction(() -> queries.findPage(status, types, page, size));
    }

    private static AssistantFinding informed(long id, long sourceId) {
        return AssistantFinding.open(id, OVERDUE_FULFILLMENT, new AssistantFindingObservation.Item(sourceId, NOW.minus(Duration.ofHours(49)), 1, Severity.INFO), NOW);
    }

    private static AssistantFinding opened(long id, AssistantFindingType type, long sourceId) {
        return AssistantFinding.open(id, type, new AssistantFindingObservation.Item(sourceId, NOW.minus(Duration.ofHours(49)), 1, Severity.WARNING), NOW);
    }

    /** 운영 비서 탐지 결과 저장 경계 JPA slice. 스케줄러 · Feign · 애플리케이션 component scan 없음. */
    @TestConfiguration(proxyBeanMethods = false)
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
        JdbcTemplateAutoConfiguration.class, TransactionAutoConfiguration.class})
    @EnableJpaAuditing
    @EnableTransactionManagement
    @EntityScan(basePackageClasses = AssistantFindingEntity.class)
    @Import({AssistantFindingRepositoryAdapter.class, AssistantFindingQueryAdapter.class, AssistantFindingStateProcessor.class})
    static class Config {
        @Bean
        AssistantFindingRepository assistantFindings(EntityManagerFactory factory) {
            return repositories(factory).getRepository(AssistantFindingRepository.class);
        }

        @Bean
        AssistantFindingScanRepository assistantFindingScans(EntityManagerFactory factory) {
            return repositories(factory).getRepository(AssistantFindingScanRepository.class);
        }

        @Bean
        SnowflakeIdGenerator assistantFindingIds() {
            return new SnowflakeIdGenerator(3, 11);
        }

        @Bean
        SampleClock assistantFindingClock() {
            return new SampleClock();
        }

        private static JpaRepositoryFactory repositories(EntityManagerFactory factory) {
            return new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(factory));
        }
    }

    static final class SampleClock extends Clock {
        volatile Instant now = NOW;
        /** 시각을 읽기 직전에 부른다 — 경합 시험이 저장 경계의 첫 시각 조회(잠금 조회 직후)에서 스레드를 맞춘다. */
        volatile Runnable onInstant;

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
            var hook = onInstant;
            if (hook != null) {
                hook.run();
            }
            return now;
        }
    }
}
