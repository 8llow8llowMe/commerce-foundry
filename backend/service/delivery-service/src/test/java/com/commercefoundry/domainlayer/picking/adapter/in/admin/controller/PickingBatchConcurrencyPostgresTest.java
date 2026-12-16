package com.commercefoundry.domainlayer.picking.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.picking.adapter.out.persistence.PickingBatchRepositoryAdapter;
import com.commercefoundry.domainlayer.picking.application.port.out.OrderPickingSnapshotQueryPort;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import com.commercefoundry.domainlayer.shipment.adapter.out.persistence.ShipmentRepositoryAdapter;
import com.commercefoundry.domainlayer.shipment.application.port.out.OrderShipmentCommandPort;
import com.commercefoundry.domainlayer.shipment.domain.model.OrderShipmentConfirmation;
import com.commercefoundry.domainlayer.shipment.domain.model.Shipment;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.ShippingScope;
import com.commercefoundry.support.DeliveryRepositoryPostgres;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 출고 묶음의 주문 점유(#742)와 같은 묶음의 동시 검수를 MockMvc 요청과 공유 PostgreSQL 의 독립 트랜잭션으로 재현한다. 주문 서비스 응답은 합성이다.
 *
 * <p>생성 경합 장벽: 점유 유일 키를 다투는 INSERT 에서 후행 쓰기는 선행 트랜잭션이 끝나기를 기다린다 — 양쪽이 INSERT 뒤에서 함께 기다리는 #1359 의 장벽은
 * 교착이라 옮기지 않는다. ① 두 생성이 점유 조회를 마치고 저장 진입에서 멈춘 것(서로 다른 PID)을 확인하고 ② 선행만 저장해 커밋 직전에 멈춘 뒤
 * ③ 후행을 풀어 후행 PID 가 선행의 트랜잭션 아이디({@code backend_xid}) 잠금을 기다리는 것({@code pg_locks})을 확인하고 ④ 선행을 커밋하거나 롤백한다.
 * 후행의 재시도 저장은 장벽을 건너뛴다.
 * 후행 트랜잭션의 5초 타임아웃 안에 선행을 풀어야 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class PickingBatchConcurrencyPostgresTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = DeliveryRepositoryPostgres.instance();

    private static final long SHIPMENT_ORDER_ID = 74201;
    private static final long CHECK_ORDER_ID = 74202;
    private static final long ROLLBACK_ORDER_ID = 74203;
    private static final long SHARED_ORDER_ID = 74204;
    private static final long LEADER_ONLY_ORDER_ID = 74205;
    private static final long TRAILER_ONLY_ORDER_ID = 74206;
    /** 한 묶음 상한(20건)을 채운 같은 주문 집합 — 반대 순서로 동시에 담는다. */
    private static final long[] REVERSED_ORDER_IDS = LongStream.rangeClosed(74221, 74240).toArray();
    /** 내림차순 요청으로 저장 순서를 보는 주문 — 가장 큰 주문은 원시 트랜잭션이 먼저 점유한다. */
    private static final long[] DESCENDING_ORDER_IDS = {74255, 74254, 74253, 74252, 74251};
    /** 원시 JDBC 로만 넣고 롤백하는 점유 행 — 묶음 행 없이 넣는다(묶음 아이디는 raw FK). */
    private static final long BLOCKER_ROW_ID = 9_742_001;
    private static final long PROBE_ROW_ID = 9_742_002;
    private static final List<Long> SYNTHETIC_ORDER_IDS = LongStream.concat(LongStream.concat(LongStream.of(SHIPMENT_ORDER_ID, CHECK_ORDER_ID,
        ROLLBACK_ORDER_ID, SHARED_ORDER_ID, LEADER_ONLY_ORDER_ID, TRAILER_ONLY_ORDER_ID), Arrays.stream(REVERSED_ORDER_IDS)),
        Arrays.stream(DESCENDING_ORDER_IDS)).boxed().toList();

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private OrderPickingSnapshotQueryPort snapshots;

    @MockitoBean
    private OrderShipmentCommandPort orderShipment;

    @MockitoSpyBean
    private PickingBatchRepositoryAdapter repository;

    @MockitoSpyBean
    private ShipmentRepositoryAdapter shipments;

    private final Set<Long> insertedBatchIds = ConcurrentHashMap.newKeySet();
    private final Set<Long> attemptedBatchIds = ConcurrentHashMap.newKeySet();
    private final List<Long> insertedShipmentIds = new ArrayList<>();

    @BeforeEach
    void trackInsertedShipments() {
        doAnswer(call -> {
            Shipment shipment = (Shipment) call.callRealMethod();
            insertedShipmentIds.add(shipment.id());
            return shipment;
        }).when(shipments).insert(any(Shipment.class));
    }

    @AfterEach
    void removeCommittedFixtures() {
        var cleanupJdbc = new NamedParameterJdbcTemplate(jdbc);
        // 저장소 슬라이스와 주문 ID를 공유하므로, 이 테스트의 실제 insert에서 얻은 ID만 삭제한다.
        List<FixtureRows> fixtures = List.of(
            new FixtureRows("picking_check", "batch_id", insertedBatchIds),
            new FixtureRows("picking_item", "batch_id", insertedBatchIds),
            new FixtureRows("picking_order", "batch_id", insertedBatchIds),
            new FixtureRows("picking_batch", "id", insertedBatchIds),
            new FixtureRows("shipment_status_history", "shipment_id", insertedShipmentIds),
            new FixtureRows("shipment", "id", insertedShipmentIds)
        ).stream().filter(rows -> !rows.ids().isEmpty()).toList();
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            fixtures.forEach(rows -> cleanupJdbc.update("delete" + rows.selection(), rows.parameters())));

        for (FixtureRows rows : fixtures) {
            assertThat(cleanupJdbc.queryForObject("select count(*)" + rows.selection(), rows.parameters(), Long.class))
                .as("정리 커밋 뒤 %s의 합성 행", rows.table()).isZero();
        }
        for (String table : List.of("picking_check", "picking_item", "picking_order", "shipment")) {
            assertThat(cleanupJdbc.queryForObject("select count(*) from delivery." + table + " where order_id in (:ids)", Map.of("ids", SYNTHETIC_ORDER_IDS),
                Long.class)).as("정리 커밋 뒤 %s의 합성 주문 행", table).isZero();
        }
    }

    @Test
    void firstCommittedBatchHoldsTheOrderSoTheWaitingRequestSavesNothingAndShipmentStaysPerOrder() throws Exception {
        long orderId = SHIPMENT_ORDER_ID;
        givenSnapshot(orderId, "PREPARING");
        var race = new CreationRace();
        doAnswer(race::insert).when(repository).insert(any(PickingBatch.class));

        List<MvcTestResult> results;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> create(orderId));
            var second = executor.submit(() -> create(orderId));
            try {
                List<Writer> writers = race.awaitBothEntered();
                assertThat(jdbc.queryForObject("select count(*) from delivery.picking_order where order_id = ?", Long.class, orderId)).isZero();
                race.stage(writers.get(0), writers.get(1), true);
            } finally {
                race.releaseAll();
            }
            results = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }

        long batchId = assertCreatedAndRejected(results, "DELIVERY_041");
        assertCommittedBatches(Set.of(batchId));
        assertThat(targetBatches(orderId)).containsExactly(batchId);
        assertThat(holdingBatch(orderId)).isEqualTo(batchId);
        assertThat(detail(batchId)).bodyJson().extractingPath("$.dataBody.orders[0].quantities[0].quantity").isEqualTo(2);

        assertInspection(check(batchId, orderId), true);
        assertThat(jdbc.queryForObject("select count(*) from delivery.shipment where order_id = ?", Long.class, orderId)).isZero();
        verifyNoInteractions(orderShipment);

        given(orderShipment.ship(eq(orderId), anyLong(), any()))
            .willReturn(new OrderShipmentConfirmation(orderId, TestTokens.MEMBER_ID, "SHIPPING", ShippingScope.DOMESTIC));
        var shipped = registerShipment(orderId, "SYNTH-742-A");
        assertThat(shipped).hasStatusOk();
        assertThat(shipped).bodyJson().extractingPath("$.dataBody.results[0].result").isEqualTo("REGISTERED");
        assertInspection(detail(batchId), true);

        // 첫 송장 뒤 같은 주문만 다시 요청하면 주문 상태로 먼저 빠진다 — 점유를 보기 전에 033 이다
        givenSnapshot(orderId, "SHIPPING");
        var ineligible = create(orderId);
        assertThat(ineligible).hasStatus(409);
        assertThat(ineligible).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_033");
        // 새 묶음은 현재 주문 상태를 조회하지만, 기존 묶음 검수는 저장된 스냅숏을 쓴다 — 다른 수량(재생 아님)으로 다시 확인해도 주문을 조회하지 않는다
        clearInvocations(snapshots);
        var recheck = check(batchId, orderId, 1);
        assertInspection(recheck, true);
        assertThat(jdbc.queryForList("select failure from delivery.picking_check where batch_id = ? order by attempt_no", String.class, batchId))
            .containsExactly("NONE", "ALREADY_CHECKED");
        verifyNoInteractions(snapshots);

        var duplicateShipment = registerShipment(orderId, "SYNTH-742-B");
        assertThat(duplicateShipment).hasStatusOk();
        assertThat(duplicateShipment).bodyJson().extractingPath("$.dataBody.results[0].errorCode").isEqualTo("DELIVERY_019");
        assertThat(jdbc.queryForMap("select tracking_number, order_synced from delivery.shipment where order_id = ?", orderId))
            .containsEntry("tracking_number", "SYNTH-742-A").containsEntry("order_synced", true);
        verify(orderShipment).ship(eq(orderId), anyLong(), any());
        verifyNoMoreInteractions(orderShipment);
        assertThat(race.calls()).as("후행은 재시도에서 041 로 끝나 다시 저장하지 않는다").isEqualTo(2);
    }

    @Test
    void rolledBackLeaderReleasesTheOrderToTheWaitingRequest() throws Exception {
        long orderId = ROLLBACK_ORDER_ID;
        givenSnapshot(orderId, "PREPARING");
        var race = new CreationRace();
        doAnswer(race::insert).when(repository).insert(any(PickingBatch.class));

        List<MvcTestResult> results;
        Writer leader;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> create(orderId));
            var second = executor.submit(() -> create(orderId));
            try {
                List<Writer> writers = race.awaitBothEntered();
                leader = writers.get(0);
                race.stage(leader, writers.get(1), false);
            } finally {
                race.releaseAll();
            }
            results = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }

        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(201, 500);
        long batchId = createdId(results.stream().filter(result -> result.getResponse().getStatus() == 201).findFirst().orElseThrow());
        assertThat(batchId).isNotEqualTo(leader.batchId());
        assertCommittedBatches(Set.of(batchId));
        assertThat(targetBatches(orderId)).containsExactly(batchId);
        assertThat(holdingBatch(orderId)).isEqualTo(batchId);
        assertThat(race.calls()).as("후행은 첫 저장에서 점유를 얻는다").isEqualTo(2);
    }

    @Test
    void overlappingRequestsExcludeOnlyTheContendedOrderFromTheLaterBatch() throws Exception {
        long shared = SHARED_ORDER_ID;
        givenSnapshots(shared, LEADER_ONLY_ORDER_ID);
        givenSnapshots(shared, TRAILER_ONLY_ORDER_ID);
        var race = new CreationRace();
        doAnswer(race::insert).when(repository).insert(any(PickingBatch.class));

        MvcTestResult leaderResult;
        MvcTestResult trailerResult;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var withLeaderOnly = executor.submit(() -> create(shared, LEADER_ONLY_ORDER_ID));
            var withTrailerOnly = executor.submit(() -> create(shared, TRAILER_ONLY_ORDER_ID));
            try {
                List<Writer> writers = race.awaitBothEntered();
                Writer leader = writers.stream().filter(writer -> writer.orderIds().contains(LEADER_ONLY_ORDER_ID)).findFirst().orElseThrow();
                Writer trailer = writers.stream().filter(writer -> writer != leader).findFirst().orElseThrow();
                race.stage(leader, trailer, true);
            } finally {
                race.releaseAll();
            }
            leaderResult = withLeaderOnly.get(15, TimeUnit.SECONDS);
            trailerResult = withTrailerOnly.get(15, TimeUnit.SECONDS);
        }

        long leaderBatchId = createdId(leaderResult);
        assertThat(leaderResult).bodyJson().extractingPath("$.dataBody.orders[*].orderId")
            .isEqualTo(List.of(Long.toString(shared), Long.toString(LEADER_ONLY_ORDER_ID)));
        assertThat(leaderResult).bodyJson().extractingPath("$.dataBody.exclusions.length()").isEqualTo(0);
        long trailerBatchId = createdId(trailerResult);
        assertThat(trailerResult).bodyJson().extractingPath("$.dataBody.orders[*].orderId").isEqualTo(List.of(Long.toString(TRAILER_ONLY_ORDER_ID)));
        assertThat(trailerResult).bodyJson().extractingPath("$.dataBody.exclusions[0].orderId").isEqualTo(Long.toString(shared));
        assertThat(trailerResult).bodyJson().extractingPath("$.dataBody.exclusions[0].reason.code").isEqualTo("IN_ANOTHER_BATCH");

        assertCommittedBatches(Set.of(leaderBatchId, trailerBatchId));
        assertThat(targetBatches(shared)).containsExactly(leaderBatchId);
        assertThat(holdingBatch(shared)).isEqualTo(leaderBatchId);
        assertThat(holdingBatch(LEADER_ONLY_ORDER_ID)).isEqualTo(leaderBatchId);
        assertThat(holdingBatch(TRAILER_ONLY_ORDER_ID)).isEqualTo(trailerBatchId);
        assertThat(race.calls()).as("후행은 새 판정으로 한 번 더 저장한다").isEqualTo(3);
    }

    /**
     * [X,Y] 대 [Y,X] — 같은 주문 집합을 반대 순서로 동시에 담는다(장벽에서 함께 푼다). 대상 행을 주문 아이디 순으로 넣지 않으면 두 INSERT 가 서로의 점유를
     * 기다려 교착(40P01, 500)이 날 수 있다. 상한 20건을 채워도 한 묶음의 INSERT 가 한 번에 흘러가 교착 창이 좁으므로, 이 시험은 수렴(201 하나와 409 하나,
     * 주문마다 점유 1건)만 본다 — 정렬 자체는 {@link #targetRowsAreInsertedInAscendingOrderIdOrder} 가 결정적으로 본다.
     */
    @RepeatedTest(3)
    void reversedRequestsForTheSameOrdersConvergeWithoutDeadlock() throws Exception {
        long[] forwardIds = REVERSED_ORDER_IDS;
        long[] reversedIds = LongStream.range(0, forwardIds.length).map(index -> forwardIds[forwardIds.length - 1 - (int) index]).toArray();
        givenSnapshots(forwardIds);
        givenSnapshots(reversedIds);
        var race = new CreationRace();
        doAnswer(race::insert).when(repository).insert(any(PickingBatch.class));

        List<MvcTestResult> results;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var forward = executor.submit(() -> create(forwardIds));
            var reversed = executor.submit(() -> create(reversedIds));
            try {
                race.awaitBothEntered();
            } finally {
                race.releaseAll();
            }
            results = List.of(forward.get(15, TimeUnit.SECONDS), reversed.get(15, TimeUnit.SECONDS));
        }

        long batchId = assertCreatedAndRejected(results, "DELIVERY_041");
        assertCommittedBatches(Set.of(batchId));
        for (long orderId : forwardIds) {
            assertThat(targetBatches(orderId)).as("주문 %d 의 대상 행", orderId).containsExactly(batchId);
            assertThat(holdingBatch(orderId)).isEqualTo(batchId);
        }
    }

    /**
     * 대상 행을 주문 아이디 오름차순으로 넣는다 — 결정적으로 본다. 원시 JDBC 트랜잭션(차단)이 가장 큰 주문의 점유 행을 넣고 커밋하지 않은 채 앱이 내림차순 요청을
     * 저장하게 하고, 앱이 차단 트랜잭션을 기다리는 것을 확인한다. 그다음 따로 연 탐침 트랜잭션이 가장 작은 주문의 점유 행을 짧은 {@code lock_timeout} 으로 넣어 본다 —
     * 앱이 그 행을 이미 넣었으면 앱을 기다리다 55P03 이다(요청 순서대로 넣으면 앱은 첫 행인 가장 큰 주문에서 멈춰 탐침이 바로 들어간다). 차단 트랜잭션이 직접 넣어 보지
     * 않는 것은 차단과 앱이 서로를 기다려 교착이 되기 때문이다. 차단을 롤백하면 앱 요청은 201 로 끝난다 — 앱 트랜잭션 5초 안에 끝낸다.
     */
    @Test
    void targetRowsAreInsertedInAscendingOrderIdOrder() throws Exception {
        long largest = DESCENDING_ORDER_IDS[0];
        long smallest = DESCENDING_ORDER_IDS[DESCENDING_ORDER_IDS.length - 1];
        givenSnapshots(DESCENDING_ORDER_IDS);
        var appPid = new AtomicInteger();
        doAnswer(call -> {
            attemptedBatchIds.add(((PickingBatch) call.getArgument(0)).id());
            appPid.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
            return insertAndTrackBatch(call);
        }).when(repository).insert(any(PickingBatch.class));

        MvcTestResult result;
        try (Connection blocker = rawConnection(); Connection probe = rawConnection();
            var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            insertHoldingRow(blocker, BLOCKER_ROW_ID, largest);
            var request = executor.submit(() -> create(DESCENDING_ORDER_IDS));
            try {
                awaitLockWait(awaitPid(appPid), pidOf(blocker));
                try (var statement = probe.createStatement()) {
                    statement.execute("set local lock_timeout = '200ms'");
                }
                assertThatThrownBy(() -> insertHoldingRow(probe, PROBE_ROW_ID, smallest)).as("앱이 가장 작은 주문을 먼저 넣었다")
                    .isInstanceOfSatisfying(SQLException.class, failure -> assertThat(failure.getSQLState()).isEqualTo("55P03"));
            } finally {
                probe.rollback();
                blocker.rollback();
            }
            result = request.get(15, TimeUnit.SECONDS);
        }

        long batchId = createdId(result);
        assertCommittedBatches(Set.of(batchId));
        for (long orderId : DESCENDING_ORDER_IDS) {
            assertThat(holdingBatch(orderId)).isEqualTo(batchId);
        }
    }

    @Test
    void concurrentChecksOnTheSameBatchCommitOnceAndReplayTheWinningInspection() throws Exception {
        doAnswer(this::insertAndTrackBatch).when(repository).insert(any(PickingBatch.class));
        long orderId = CHECK_ORDER_ID;
        givenSnapshot(orderId, "PREPARING");
        long batchId = createdId(create(orderId));
        long originalVersion = versionOf(batchId);
        var writers = new ConcurrentTransactions();
        var versions = new ConcurrentLinkedQueue<Long>();
        doAnswer(call -> {
            PickingBatch candidate = call.getArgument(0);
            versions.add(candidate.version());
            writers.pause(jdbc);
            return call.callRealMethod();
        }).when(repository).addCheck(any(PickingBatch.class));

        List<MvcTestResult> results;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> check(batchId, orderId));
            var second = executor.submit(() -> check(batchId, orderId));
            try {
                writers.assertBothTransactionsActive();
                assertThat(versions).containsExactly(originalVersion, originalVersion);
            } finally {
                writers.release();
            }
            results = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }

        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        assertThat(results.stream().filter(result -> result.getResponse().getStatus() == 409)).singleElement()
            .satisfies(result -> assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_037"));
        assertInspection(detail(batchId), true);
        assertInspection(check(batchId, orderId), true);
        assertThat(versionOf(batchId)).isEqualTo(originalVersion + 1);
        assertThat(jdbc.queryForList("select attempt_no from delivery.picking_check where batch_id = ?", Integer.class, batchId)).containsExactly(1);
        verifyNoInteractions(orderShipment);
    }

    private PickingBatch insertAndTrackBatch(InvocationOnMock call) throws Throwable {
        PickingBatch batch = (PickingBatch) call.callRealMethod();
        insertedBatchIds.add(batch.id());
        return batch;
    }

    /** 201 한 건과 지정 코드의 409 한 건 — 5xx 없이 수렴했다. 201 의 묶음 아이디를 돌려준다. */
    private static long assertCreatedAndRejected(List<MvcTestResult> results, String rejectedCode) {
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(201, 409);
        assertThat(results.stream().filter(result -> result.getResponse().getStatus() == 409)).singleElement().satisfies(result -> {
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(rejectedCode);
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        });
        return createdId(results.stream().filter(result -> result.getResponse().getStatus() == 201).findFirst().orElseThrow());
    }

    /** 시도한 묶음 중 DB 에 남은 것은 201 로 답한 묶음뿐이고, 진 시도의 묶음 · 주문 · 품목 행은 없다(빈 묶음 · 고아 품목 0). */
    private void assertCommittedBatches(Set<Long> created) {
        var named = new NamedParameterJdbcTemplate(jdbc);
        Map<String, ?> attempted = Map.of("ids", Set.copyOf(attemptedBatchIds));
        assertThat(named.queryForList("select id from delivery.picking_batch where id in (:ids)", attempted, Long.class))
            .containsExactlyInAnyOrderElementsOf(created);
        Set<Long> lost = new HashSet<>(attemptedBatchIds);
        lost.removeAll(created);
        if (!lost.isEmpty()) {
            Map<String, ?> lostIds = Map.of("ids", lost);
            for (String table : List.of("picking_order", "picking_item", "picking_check")) {
                assertThat(named.queryForObject("select count(*) from delivery." + table + " where batch_id in (:ids)", lostIds, Long.class))
                    .as("진 시도의 %s 행", table).isZero();
            }
        }
        assertThat(named.queryForObject("select count(*) from delivery.picking_item i where i.batch_id in (:ids) and not exists (select 1 from "
            + "delivery.picking_order o where o.batch_id = i.batch_id and o.order_id = i.order_id and o.exclusion_reason is null)", attempted, Long.class))
            .as("대상 행 없는 품목").isZero();
    }

    private List<Long> targetBatches(long orderId) {
        return jdbc.queryForList("select batch_id from delivery.picking_order where order_id = ? and exclusion_reason is null", Long.class, orderId);
    }

    private long holdingBatch(long orderId) {
        return jdbc.queryForObject("select batch_id from delivery.picking_order where open_order_id = ?", Long.class, orderId);
    }

    private void givenSnapshot(long orderId, String status) {
        given(snapshots.findAll(List.of(orderId)))
            .willReturn(List.of(new PickingSnapshot(orderId, status, "KR", List.of(new PickingSnapshot.Line(10, 2, false)))));
    }

    private void givenSnapshots(long... orderIds) {
        given(snapshots.findAll(Arrays.stream(orderIds).boxed().toList())).willReturn(Arrays.stream(orderIds)
            .mapToObj(orderId -> new PickingSnapshot(orderId, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false)))).toList());
    }

    private static long createdId(MvcTestResult result) {
        assertThat(result).hasStatus(201);
        String location = result.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).startsWith(PickingBatchAdminController.PATH + "/");
        return Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
    }

    private MvcTestResult create(long... orderIds) {
        String ids = Arrays.stream(orderIds).mapToObj(orderId -> "\"" + orderId + "\"").collect(Collectors.joining(","));
        return post(PickingBatchAdminController.PATH, "{\"orderIds\":[" + ids + "]}");
    }

    private MvcTestResult detail(long batchId) {
        return mvc.get().uri(PickingBatchAdminController.PATH + "/{id}", batchId).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
    }

    private MvcTestResult check(long batchId, long orderId) {
        return check(batchId, orderId, 2);
    }

    private MvcTestResult check(long batchId, long orderId, int quantity) {
        return post(PickingBatchAdminController.PATH + "/%d/orders/%d/checks".formatted(batchId, orderId), """
            {"quantities":{"10":%d}}
            """.formatted(quantity));
    }

    private MvcTestResult registerShipment(long orderId, String trackingNumber) {
        return post("/api/v1/admin/deliveries", """
            {"items":[{"orderId":"%d","carrier":"LOTTE","trackingNumber":"%s"}]}
            """.formatted(orderId, trackingNumber));
    }

    private MvcTestResult post(String path, String body) {
        return mvc.post().uri(path).header(HttpHeaders.AUTHORIZATION, bearer()).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String bearer() {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.MANAGER).tokenValue();
    }

    private static void assertInspection(MvcTestResult result, boolean complete) {
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(complete);
    }

    private long versionOf(long batchId) {
        return jdbc.queryForObject("select version from delivery.picking_batch where id = ?", Long.class, batchId);
    }

    private record FixtureRows(String table, String idColumn, Collection<Long> ids) {

        String selection() {
            return " from delivery." + table + " where " + idColumn + " in (:ids)";
        }

        Map<String, ?> parameters() {
            return Map.of("ids", ids);
        }
    }

    /** 저장 진입 장벽에 멈춘 생성 요청 하나 — 요청 트랜잭션의 PostgreSQL PID 와 담으려는 주문. */
    private record Writer(long batchId, List<Long> orderIds, int pid, CountDownLatch mayWrite, CountDownLatch written, CountDownLatch mayFinish,
        AtomicBoolean commit) {

        void release(boolean commitAfterWrite) {
            commit.set(commitAfterWrite);
            mayWrite.countDown();
            mayFinish.countDown();
        }
    }

    /** 생성 경합 장벽. 처음 두 저장 호출만 멈추고, 세 번째부터(후행의 재시도)는 그대로 저장한다. */
    private final class CreationRace {
        private final AtomicInteger calls = new AtomicInteger();
        private final CountDownLatch bothEntered = new CountDownLatch(2);
        private final List<Writer> writers = new CopyOnWriteArrayList<>();

        Object insert(InvocationOnMock call) throws Throwable {
            PickingBatch candidate = call.getArgument(0);
            attemptedBatchIds.add(candidate.id());
            if (calls.incrementAndGet() > 2) {
                return insertAndTrackBatch(call);
            }
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            Writer writer = new Writer(candidate.id(), candidate.orders().stream().map(PickingSnapshot::orderId).toList(),
                jdbc.queryForObject("select pg_backend_pid()", Integer.class), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1),
                new AtomicBoolean(true));
            writers.add(writer);
            bothEntered.countDown();
            await(writer.mayWrite());
            PickingBatch saved = insertAndTrackBatch(call);
            writer.written().countDown();
            await(writer.mayFinish());
            if (!writer.commit().get()) {
                throw new IllegalStateException("synthetic rollback after the leader wrote its rows");
            }
            return saved;
        }

        int calls() {
            return calls.get();
        }

        /** 두 생성이 점유 조회를 마치고 저장 진입에 도착했다 — 서로 다른 PostgreSQL 연결이다. 도착 순서대로 돌려준다. */
        List<Writer> awaitBothEntered() throws InterruptedException {
            assertThat(bothEntered.await(8, TimeUnit.SECONDS)).as("저장 진입에 도착한 생성: %s", writers).isTrue();
            assertThat(writers).extracting(Writer::pid).doesNotHaveDuplicates();
            return List.copyOf(writers);
        }

        /** 선행만 저장해 커밋 직전에 세우고, 후행이 선행 트랜잭션을 기다리는 것을 본 뒤 선행을 커밋(또는 롤백)한다. */
        void stage(Writer leader, Writer trailer, boolean commitLeader) throws InterruptedException {
            leader.mayWrite().countDown();
            assertThat(leader.written().await(4, TimeUnit.SECONDS)).as("선행 저장").isTrue();
            trailer.release(true);
            awaitLockWait(trailer.pid(), leader.pid());
            leader.release(commitLeader);
        }

        /** 장벽에 걸린 요청을 모두 푼다 — 단언이 실패해도 요청 스레드가 남지 않게 한다. */
        void releaseAll() {
            writers.forEach(writer -> {
                writer.mayWrite().countDown();
                writer.mayFinish().countDown();
            });
        }

        private static void await(CountDownLatch latch) throws InterruptedException {
            assertThat(latch.await(8, TimeUnit.SECONDS)).isTrue();
        }
    }

    /** {@code waiterPid} 가 {@code holderPid} 의 트랜잭션 아이디({@code backend_xid}) ShareLock 을 기다린다(점유 유일 키 검사) — 짧게 폴링한다. */
    private void awaitLockWait(int waiterPid, int holderPid) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            Long waiting = jdbc.queryForObject("""
                select count(*) from pg_locks l join pg_stat_activity a on a.pid = l.pid
                 where l.pid = ? and l.locktype = 'transactionid' and l.mode = 'ShareLock' and not l.granted and a.wait_event_type = 'Lock'
                   and l.transactionid = (select holder.backend_xid from pg_stat_activity holder where holder.pid = ?)
                """, Long.class, waiterPid, holderPid);
            if (waiting != null && waiting == 1) {
                return;
            }
            Thread.sleep(20);
        }
        fail("PID %d 가 PID %d 의 트랜잭션 잠금을 기다리지 않는다", waiterPid, holderPid);
    }

    /** 앱 저장 진입에서 기록한 요청 트랜잭션의 PID — 짧게 폴링한다. */
    private static int awaitPid(AtomicInteger pid) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (pid.get() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(pid.get()).as("앱 저장 진입").isPositive();
        return pid.get();
    }

    /** 앱 커넥션 풀 밖의 원시 JDBC 트랜잭션(자동 커밋 끔). */
    private static Connection rawConnection() throws SQLException {
        Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        connection.setAutoCommit(false);
        return connection;
    }

    private static int pidOf(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("select pg_backend_pid()")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    /** 합성 점유 행 하나 — 앱 묶음과 겹치지 않는 묶음 아이디(행 아이디와 같게)로 넣는다. */
    private static void insertHoldingRow(Connection connection, long rowId, long orderId) throws SQLException {
        try (var statement = connection.prepareStatement("insert into delivery.picking_order (id, created_at, updated_at, batch_id, order_id, order_status, "
            + "country_code, open_order_id) values (?, now(), now(), ?, ?, 'PREPARING', 'KR', ?)")) {
            statement.setLong(1, rowId);
            statement.setLong(2, rowId);
            statement.setLong(3, orderId);
            statement.setLong(4, orderId);
            statement.executeUpdate();
        }
    }

    private static final class ConcurrentTransactions {
        private final CountDownLatch ready = new CountDownLatch(2);
        private final CountDownLatch mayFinish = new CountDownLatch(1);
        private final ConcurrentLinkedQueue<Integer> backendPids = new ConcurrentLinkedQueue<>();

        void pause(JdbcTemplate jdbc) throws InterruptedException {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            backendPids.add(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
            ready.countDown();
            assertThat(mayFinish.await(8, TimeUnit.SECONDS)).isTrue();
        }

        void assertBothTransactionsActive() throws InterruptedException {
            assertThat(ready.await(8, TimeUnit.SECONDS)).as("대기 지점에 도착한 PostgreSQL PID: %s", backendPids).isTrue();
            assertThat(backendPids).hasSize(2).doesNotHaveDuplicates();
        }

        void release() {
            mayFinish.countDown();
        }
    }
}
