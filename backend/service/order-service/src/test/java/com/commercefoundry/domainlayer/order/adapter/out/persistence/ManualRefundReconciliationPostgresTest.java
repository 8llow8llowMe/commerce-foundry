package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.adapter.in.scheduler.ManualRefundReconciliationScheduler;
import com.commercefoundry.domainlayer.order.adapter.out.client.ManualRefundCandidateClientAdapter;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.ManualRefundReconciliationClient;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.ManualRefundScanCursorRepository;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundReconciliationStore;
import com.commercefoundry.domainlayer.order.application.service.ManualRefundReconciliationFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundCandidateProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundReconciliationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservation;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import com.commercefoundry.global.properties.ManualRefundReconciliationProperties;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ManualRefundReconciliationPostgresTest extends ManualRefundReconciliationPersistenceContract {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long INITIAL_UPPER = 10_000L;
    private static final long LATE_LOW = 5L;
    private static final long LATE_HIGH = 10_010L;
    private static final Set<Long> FINISHED_CLAIMS = Set.of(990L, 1_020L, 9_990L);

    @Autowired private ManualRefundScanCursorRepository cursors;
    @Autowired private DataSource dataSource;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Test
    void convergesAcrossBoundedTicksCollectorRestartAndTheNextSweep() {
        seedPaginationFacts();
        var originalOrders = jdbc.queryForList("select * from orders.orders order by id");
        var originalClaims = jdbc.queryForList("select * from orders.claim order by id");
        var candidates = new TreeSet<>(LongStream.rangeClosed(1, 1_000).map(index -> index * 10).boxed().toList());
        var requests = new ArrayList<CandidateRequest>();
        var failNextPage = new AtomicBoolean();
        when(payment.candidates(anyLong(), nullable(Long.class), anyInt())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var request = new CandidateRequest(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
            requests.add(request);
            if (failNextPage.getAndSet(false)) {
                throw new IllegalStateException("synthetic source failure on the second page");
            }
            return candidateResponse(candidates, request);
        });

        var firstPageCursor = new ManualRefundScanCursor(1, 1_000, INITIAL_UPPER);
        var resumedAt = NOW.plusSeconds(1);
        var nextSweepAt = resumedAt.plus(GRACE);
        collectorContext().run(context -> {
            assertThat(context).hasNotFailed();
            var scheduler = context.getBean(ManualRefundReconciliationScheduler.class);
            scheduler.scan();
            assertThat(processor.cursor()).isEqualTo(firstPageCursor);
            var firstPageIds = observedIds();
            assertThat(firstPageIds).containsExactlyElementsOf(unresolvedIds(candidates.headSet(1_000L, true)));
            assertThat(requests).containsExactly(new CandidateRequest(0, null, 100));
            var firstPageObservations = observationRows();

            candidates.add(LATE_LOW);
            candidates.add(LATE_HIGH);
            when(clock.instant()).thenReturn(resumedAt);
            failNextPage.set(true);
            scheduler.scan();
            assertThat(processor.cursor()).isEqualTo(firstPageCursor);
            assertThat(observationRows()).isEqualTo(firstPageObservations);
        });

        // 수집기 빈과 트랜잭션 프록시를 다시 만들고 같은 PostgreSQL 데이터만 이어서 읽는다.
        collectorContext().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ManualRefundReconciliationProcessor.class).cursor()).isEqualTo(firstPageCursor);
            var scheduler = context.getBean(ManualRefundReconciliationScheduler.class);
            for (int page = 2; page <= 10; page++) {
                scheduler.scan();
                var expected = page == 10 ? new ManualRefundScanCursor(10, 0, null)
                    : new ManualRefundScanCursor(page, page * 1_000L, INITIAL_UPPER);
                assertThat(processor.cursor()).isEqualTo(expected);
            }
            assertThat(observedIds()).containsExactlyElementsOf(unresolvedIds(candidates.subSet(10L, true, INITIAL_UPPER, true)));
            assertThat(visibleIds()).containsExactly(1_000L, 1_010L, INITIAL_UPPER);

            when(clock.instant()).thenReturn(nextSweepAt);
            for (int page = 1; page <= 11; page++) {
                scheduler.scan();
                var expected = page == 11 ? new ManualRefundScanCursor(21, 0, null)
                    : new ManualRefundScanCursor(10L + page, page * 1_000L - 10, LATE_HIGH);
                assertThat(processor.cursor()).isEqualTo(expected);
            }
        });

        assertThat(requests).containsExactlyElementsOf(expectedRequests());
        assertThat(jdbc.queryForObject("select count(*) from orders.manual_refund_scan_cursor", Long.class)).isOne();
        assertThat(observedIds()).containsExactlyElementsOf(unresolvedIds(candidates));
        assertThat(visibleIds()).containsExactlyElementsOf(unresolvedIds(candidates));
        assertThat(observationRows()).allSatisfy(observation -> {
            long claimId = observation.claimId();
            var firstObservedAt = claimId <= 1_000 ? NOW : resumedAt;
            if (claimId == LATE_LOW || claimId == LATE_HIGH) {
                firstObservedAt = nextSweepAt;
            }
            assertThat(observation.firstObservedAt()).isEqualTo(firstObservedAt);
            assertThat(observation.lastObservedAt()).isEqualTo(nextSweepAt);
            assertThat(observation.reason()).isEqualTo(expectedReason(observation.claimId()));
        });
        assertThat(jdbc.queryForList("select * from orders.orders order by id")).isEqualTo(originalOrders);
        assertThat(jdbc.queryForList("select * from orders.claim order by id")).isEqualTo(originalClaims);
    }

    @Test
    @Timeout(20)
    @ExtendWith(OutputCaptureExtension.class)
    void retriesTheSamePageAfterPostgresCancelsTheClaimLookup(CapturedOutput output) {
        seedPaginationFacts();
        var candidates = new TreeSet<>(LongStream.rangeClosed(1, 1_000).map(index -> index * 10).boxed().toList());
        var requests = new ArrayList<CandidateRequest>();
        when(payment.candidates(anyLong(), nullable(Long.class), anyInt())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var request = new CandidateRequest(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
            requests.add(request);
            return candidateResponse(candidates, request);
        });
        var originalOrders = jdbc.queryForList("select * from orders.orders order by id");
        var originalClaims = jdbc.queryForList("select * from orders.claim order by id");

        collectorContext().run(context -> {
            assertThat(context).hasNotFailed();
            var scheduler = context.getBean(ManualRefundReconciliationScheduler.class);
            scheduler.scan();
            var firstPage = new ManualRefundScanCursor(1, 1_000, INITIAL_UPPER);
            assertThat(processor.cursor()).isEqualTo(firstPage);
            var firstObservations = observationRows();
            var firstAlert = alertObservation.observe();
            assertThat(firstObservations).hasSize(99);
            assertThat(visibleIds()).containsExactly(1_000L);

            when(clock.instant()).thenReturn(NOW.plusSeconds(1));
            cancelClaimLookup(scheduler);
            assertThat(output.getAll()).contains("SQLState: 57014", "manual refund reconciliation page failed");
            assertThat(processor.cursor()).isEqualTo(firstPage);
            assertThat(observationRows()).isEqualTo(firstObservations);
            var failedAlert = alertObservation.observe();
            assertThat(failedAlert.scanGeneration()).isEqualTo(firstAlert.scanGeneration());
            assertThat(failedAlert.permanentDivergence()).isEqualTo(firstAlert.permanentDivergence());

            var resumedAt = NOW.plusSeconds(2);
            when(clock.instant()).thenReturn(resumedAt);
            int beforeResumedTick = output.getOut().length();
            measureTick(scheduler, "resumed");
            var resumedSql = output.getOut().substring(beforeResumedTick).lines()
                .filter(line -> line.startsWith("Hibernate: select ") && line.contains(" in ("))
                .map(line -> line.substring("Hibernate: ".length())).toList();
            assertThat(resumedSql).hasSize(3);
            assertThat(processor.cursor()).isEqualTo(new ManualRefundScanCursor(2, 2_000, INITIAL_UPPER));
            assertThat(alertObservation.observe().scanGeneration()).isEqualTo(firstAlert.scanGeneration() + 1);
            assertThat(visibleIds()).containsExactly(1_000L, 1_010L);
            assertThat(observedIds()).containsExactlyElementsOf(unresolvedIds(candidates.headSet(2_000L, true)));
            assertThat(observationRows()).filteredOn(row -> row.claimId() > 1_000).hasSize(99)
                .allSatisfy(row -> {
                    assertThat(row.firstObservedAt()).isEqualTo(resumedAt);
                    assertThat(row.lastObservedAt()).isEqualTo(resumedAt);
                });
            var claimIds = List.copyOf(candidates.subSet(1_000L, false, 2_000L, true));
            var orderIds = claimIds.stream().map(id -> id + 20_000).toList();
            jdbc.execute("analyze orders.claim, orders.orders, orders.manual_refund_observation");
            explainResumedLookup(resumedSql, "claim", claimIds, 100);
            explainResumedLookup(resumedSql, "orders", orderIds, 100);
            explainResumedLookup(resumedSql, "manual_refund_observation", claimIds, 99);
        });

        assertThat(requests).containsExactly(new CandidateRequest(0, null, 100),
            new CandidateRequest(1_000, INITIAL_UPPER, 100), new CandidateRequest(1_000, INITIAL_UPPER, 100));
        assertThat(jdbc.queryForList("select * from orders.orders order by id")).isEqualTo(originalOrders);
        assertThat(jdbc.queryForList("select * from orders.claim order by id")).isEqualTo(originalClaims);
    }

    private void explainResumedLookup(List<String> statements, String table, List<Long> ids, int rows) {
        var lookups = statements.stream().filter(sql -> sql.contains(" from orders." + table + " ")).toList();
        assertThat(lookups).hasSize(1);
        var sql = lookups.getFirst();
        int parameterCount = (int) sql.chars().filter(character -> character == '?').count();
        assertThat(ids).hasSize(100);
        assertThat(parameterCount).isBetween(100, 128);
        // IN 패딩은 같은 값을 반복한다. 합성 키 집합을 유지하고 빈 슬롯만 채워 커밋된 페이지를 재조회한다.
        var bindings = new ArrayList<>(ids);
        while (bindings.size() < parameterCount) {
            bindings.add(ids.getLast());
        }
        var plan = JSON.readTree(jdbc.queryForObject("explain (analyze, buffers, format json) " + sql,
            String.class, bindings.toArray())).get(0);
        assertThat(plan.path("Plan").path("Actual Rows").asInt()).isEqualTo(rows);
        assertThat(plan.path("Plan").has("Shared Hit Blocks")).isTrue();
        assertThat(plan.has("Execution Time")).isTrue();
        System.out.println("refund reconciliation resumed " + table + " SQL=" + sql
            + " keys=" + ids.size() + " parameters=" + parameterCount);
        System.out.println(plan.toPrettyString());
    }

    private void cancelClaimLookup(ManualRefundReconciliationScheduler scheduler) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor(); var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("lock table orders.claim in access exclusive mode");
                // 페이지 트랜잭션의 JDBC 제한이 깨져도 시험이 락을 해제한다.
                executor.submit(() -> measureTick(scheduler, "locked")).get(12, TimeUnit.SECONDS);
            } finally {
                blocker.rollback();
            }
        }
    }

    private static void measureTick(ManualRefundReconciliationScheduler scheduler, String sample) {
        long started = System.nanoTime();
        scheduler.scan();
        System.out.println("refund reconciliation " + sample + " tick ms=" + Duration.ofNanos(System.nanoTime() - started).toMillis());
    }

    private ApplicationContextRunner collectorContext() {
        return new ApplicationContextRunner()
            .withUserConfiguration(CollectorTransactions.class, ManualRefundReconciliationScheduler.class, ManualRefundReconciliationFacade.class,
                ManualRefundCandidateProcessor.class, ManualRefundCandidateClientAdapter.class, ManualRefundReconciliationProcessor.class)
            .withBean(PlatformTransactionManager.class, () -> transactions)
            .withBean(ManualRefundReconciliationStore.class, () -> new ManualRefundReconciliationAdapter(cursors, observations, em))
            .withBean(ManualRefundReconciliationClient.class, () -> payment)
            .withBean(Clock.class, () -> clock)
            .withBean(CircuitBreakerRegistry.class, CircuitBreakerRegistry::ofDefaults)
            .withBean(ManualRefundReconciliationProperties.class, () -> new ManualRefundReconciliationProperties(GRACE, GRACE));
    }

    private static JsonNode candidateResponse(TreeSet<Long> candidates, CandidateRequest request) {
        assertThat(request.size()).isEqualTo(100);
        long upper = request.upper() == null ? candidates.last() : request.upper();
        var rows = candidates.subSet(request.after(), false, upper, true).stream().limit(request.size() + 1L).toList();
        var response = JSON.createObjectNode();
        response.putObject("dataHeader").put("success", true);
        var body = response.putObject("dataBody").put("upperClaimId", Long.toString(upper));
        var items = body.putArray("items");
        rows.stream().limit(request.size()).forEach(id -> items.addObject()
            .put("claimId", Long.toString(id)).put("paymentId", Long.toString(id + 30_000))
            .put("status", id % 20 == 0 ? "EXTERNAL_PG_REFUNDED" : "OFF_PG_REFUNDED"));
        if (rows.size() > request.size()) {
            body.put("nextAfterClaimId", Long.toString(rows.get(request.size() - 1)));
        } else {
            body.putNull("nextAfterClaimId");
        }
        return response;
    }

    private static List<CandidateRequest> expectedRequests() {
        var expected = new ArrayList<>(List.of(new CandidateRequest(0, null, 100), new CandidateRequest(1_000, INITIAL_UPPER, 100)));
        LongStream.rangeClosed(1, 9).forEach(page -> expected.add(new CandidateRequest(page * 1_000, INITIAL_UPPER, 100)));
        expected.add(new CandidateRequest(0, null, 100));
        LongStream.rangeClosed(1, 10).forEach(page -> expected.add(new CandidateRequest(page * 1_000 - 10, LATE_HIGH, 100)));
        return expected;
    }

    private void seedPaginationFacts() {
        // #1283 합성 주문·클레임 입력을 1,002개의 일대일 연결로 확장한다.
        jdbc.update("""
            insert into orders.orders (id, created_at, updated_at, items_amount, items_currency, member_id, payment_due_at,
                shipping_base_fee_amount, shipping_base_fee_currency, shipping_fee_amount, shipping_fee_currency,
                shipping_free_shipping_applied, shipping_policy_version, shipping_remote_area_surcharge_amount,
                shipping_remote_area_surcharge_currency, shipping_scope, status, stock_reservation_id, total_amount, total_currency, version)
            select id + 20000, now(), now(), 1000, 'KRW', 1, now(), 0, 'KRW', 0, 'KRW', false, 1, 0, 'KRW',
                'DOMESTIC', case when id in (990, 1020, 9990, 10000) then 'CANCELED' else 'PAID' end, id + 20000, 1000, 'KRW', 0
            from (select generate_series(10, 10000, 10) as id union all values (5), (10010)) fixture
            """);
        jdbc.update("""
            insert into orders.claim (id, order_id, request_key, type, status, payment_id, expected_refund_amount,
                expected_refund_currency, attempt_count, failure_code, created_at, updated_at, version)
            select id, id + 20000, gen_random_uuid(), 'CANCELLATION', status, id + 30000, 100, 'KRW', 0,
                case status when 'REFUND_FAILED' then 'REFUND_FAILED' when 'RESTORATION_FAILED' then 'STOCK_FAILURE' end, now(), now(), 0
            from (
                select id, case when id in (990, 1020, 9990) then 'COMPLETED' when id = 10000 then 'RESTORATION_FAILED'
                    when id in (5, 1000, 1010, 10010) then 'REJECTED' else 'REFUND_FAILED' end as status
                from (select generate_series(10, 10000, 10) as id union all values (5), (10010)) ids
            ) fixture
            """);
    }

    private List<ManualRefundObservation> observationRows() {
        return observations.findAll(Sort.by("claimId")).stream()
            .map(entity -> entity.toDomain()).toList();
    }

    private List<Long> observedIds() {
        return jdbc.queryForList("select claim_id from orders.manual_refund_observation order by claim_id", Long.class);
    }

    private List<Long> visibleIds() {
        return jdbc.queryForList("select claim_id from orders.manual_refund_observation where visible order by claim_id", Long.class);
    }

    private static List<Long> unresolvedIds(Iterable<Long> candidates) {
        var expected = new ArrayList<Long>();
        for (long id : candidates) {
            if (!FINISHED_CLAIMS.contains(id)) {
                expected.add(id);
            }
        }
        return expected;
    }

    private static ManualRefundObservationReason expectedReason(long id) {
        if (id == INITIAL_UPPER) {
            return ManualRefundObservationReason.RESTORATION_FAILED;
        }
        if (id == LATE_LOW || id == LATE_HIGH || id == 1_000L || id == 1_010L) {
            return ManualRefundObservationReason.PERMANENT_DIVERGENCE;
        }
        return ManualRefundObservationReason.PENDING;
    }

    private record CandidateRequest(long after, Long upper, int size) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    private static class CollectorTransactions {
    }

    @Test
    void competingPageCannotWriteWhileTheCursorIsLocked() throws Exception {
        processor.apply(processor.cursor(), finalPage(0), GRACE);
        var cursor = processor.cursor();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var transaction = new TransactionTemplate(transactions);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var winner = executor.submit(() -> transaction.executeWithoutResult(status -> {
                processor.apply(cursor, finalPage(11, 11), GRACE);
                em.flush();
                locked.countDown();
                try {
                    assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                var loser = executor.submit(() -> processor.apply(cursor, finalPage(12, 12), GRACE));
                assertThatThrownBy(() -> loser.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(PessimisticLockingFailureException.class);
            } finally {
                release.countDown();
            }
            winner.get(5, TimeUnit.SECONDS);
        }

        assertThat(observations.findById(11L)).isPresent();
        assertThat(observations.findById(12L)).isEmpty();
        assertThat(processor.cursor().generation()).isEqualTo(cursor.generation() + 1);
    }

    @Test
    void concurrentFirstPagesKeepOnlyTheWinningCursorAndObservations() throws Exception {
        var initial = processor.cursor();
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var transaction = new TransactionTemplate(transactions);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var winner = executor.submit(() -> transaction.executeWithoutResult(status -> {
                processor.apply(initial, finalPage(11, 11), GRACE);
                em.flush();
                inserted.countDown();
                try {
                    assertThat(release.await(12, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            try {
                assertThat(inserted.await(5, TimeUnit.SECONDS)).isTrue();
                var loser = executor.submit(() -> processor.apply(initial, finalPage(12, 12), GRACE));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                int waiting;
                do {
                    waiting = jdbc.queryForObject("select count(*)::int from pg_stat_activity "
                        + "where wait_event_type = 'Lock' and query ilike '%insert%manual_refund_scan_cursor%'", Integer.class);
                    if (waiting == 0) {
                        Thread.sleep(20);
                    }
                } while (waiting == 0 && System.nanoTime() < deadline);
                assertThat(waiting).isPositive();
                release.countDown();
                assertThatThrownBy(() -> loser.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(DataIntegrityViolationException.class);
            } finally {
                release.countDown();
            }
            winner.get(5, TimeUnit.SECONDS);
        }

        assertThat(observations.findById(11L)).isPresent();
        assertThat(observations.findById(12L)).isEmpty();
        assertThat(processor.cursor().generation()).isEqualTo(initial.generation() + 1);
    }

    @Test
    void capturesActualPostgresCostForTheBoundedOrderSideLookups() {
        createOrder(1);
        processor.apply(processor.cursor(), finalPage(11, 11), GRACE);

        for (String select : new String[] {
            "select id, order_id, payment_id, type, status, failure_code from orders.claim where id in (11, 12)",
            "select id from orders.orders where id in (1, 2)",
            "select claim_id, payment_id, order_id, reason, source_status, first_observed_at, last_observed_at, visible "
                + "from orders.manual_refund_observation where visible order by claim_id desc offset 0 limit 100",
            "select count(*) from orders.manual_refund_observation where visible"
        }) {
            var plan = jdbc.queryForList("explain (analyze, buffers) " + select, String.class);
            String reportedPlan = String.join("\n", plan);
            assertThat(reportedPlan).contains("actual time=", "Buffers:", "Execution Time:");
            System.out.println(reportedPlan);
        }
    }
}
