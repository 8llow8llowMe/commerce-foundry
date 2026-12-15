package com.commercefoundry.domainlayer.picking.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

/** #742 정책 결정 전 동작을 MockMvc 요청과 공유 PostgreSQL의 독립 트랜잭션으로 재현한다. 주문 서비스 응답은 합성이다. */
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
            assertThat(jdbc.queryForObject("select count(*) from delivery." + table + " where order_id in (?, ?)",
                Long.class, SHIPMENT_ORDER_ID, CHECK_ORDER_ID)).as("정리 커밋 뒤 %s의 합성 주문 행", table).isZero();
        }
    }

    @Test
    void concurrentBatchesCurrentlyKeepSeparateInspectionsAndShareTheExistingOrderShipmentBoundary() throws Exception {
        long orderId = SHIPMENT_ORDER_ID;
        givenSnapshot(orderId, "PREPARING");
        var writers = new ConcurrentTransactions();
        doAnswer(call -> {
            // 대상 주문과 항목을 실제로 flush한 뒤, 요청 트랜잭션이 아직 커밋하지 못하도록 대기한다.
            PickingBatch batch = insertAndTrackBatch(call);
            writers.pause(jdbc);
            return batch;
        }).when(repository).insert(any(PickingBatch.class));

        long firstBatchId;
        long secondBatchId;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> create(orderId));
            var second = executor.submit(() -> create(orderId));
            try {
                writers.assertBothTransactionsActive();
                assertThat(jdbc.queryForObject("select count(*) from delivery.picking_order where order_id = ?", Long.class, orderId)).isZero();
            } finally {
                writers.release();
            }
            firstBatchId = createdId(first.get(15, TimeUnit.SECONDS));
            secondBatchId = createdId(second.get(15, TimeUnit.SECONDS));
        }
        assertThat(firstBatchId).isNotEqualTo(secondBatchId);
        assertThat(jdbc.queryForList("select batch_id from delivery.picking_order where order_id = ? and exclusion_reason is null",
            Long.class, orderId)).containsExactlyInAnyOrder(firstBatchId, secondBatchId);
        assertThat(detail(firstBatchId)).bodyJson().extractingPath("$.dataBody.orders[0].quantities[0].quantity").isEqualTo(2);
        assertThat(detail(secondBatchId)).bodyJson().extractingPath("$.dataBody.orders[0].quantities[0].quantity").isEqualTo(2);

        assertInspection(check(firstBatchId, orderId), true);
        assertInspection(detail(secondBatchId), false);
        assertThat(jdbc.queryForObject("select count(*) from delivery.shipment where order_id = ?", Long.class, orderId)).isZero();
        verifyNoInteractions(orderShipment);

        given(orderShipment.ship(eq(orderId), anyLong(), any()))
            .willReturn(new OrderShipmentConfirmation(orderId, TestTokens.MEMBER_ID, "SHIPPING", ShippingScope.DOMESTIC));
        var shipped = registerShipment(orderId, "SYNTH-742-A");
        assertThat(shipped).hasStatusOk();
        assertThat(shipped).bodyJson().extractingPath("$.dataBody.results[0].result").isEqualTo("REGISTERED");
        assertInspection(detail(firstBatchId), true);
        assertInspection(detail(secondBatchId), false);

        givenSnapshot(orderId, "SHIPPING");
        var ineligible = create(orderId);
        assertThat(ineligible).hasStatus(409);
        assertThat(ineligible).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_033");
        // 새 묶음은 현재 주문 상태를 조회하지만, 기존 묶음 검수는 각자의 저장된 스냅숏을 사용한다.
        assertInspection(check(secondBatchId, orderId), true);
        assertThat(jdbc.queryForList("select batch_id from delivery.picking_check where order_id = ? and failure = 'NONE'",
            Long.class, orderId)).containsExactlyInAnyOrder(firstBatchId, secondBatchId);

        var duplicateShipment = registerShipment(orderId, "SYNTH-742-B");
        assertThat(duplicateShipment).hasStatusOk();
        assertThat(duplicateShipment).bodyJson().extractingPath("$.dataBody.results[0].errorCode").isEqualTo("DELIVERY_019");
        assertThat(jdbc.queryForMap("select tracking_number, order_synced from delivery.shipment where order_id = ?", orderId))
            .containsEntry("tracking_number", "SYNTH-742-A").containsEntry("order_synced", true);
        verify(orderShipment).ship(eq(orderId), anyLong(), any());
        verifyNoMoreInteractions(orderShipment);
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

    private void givenSnapshot(long orderId, String status) {
        given(snapshots.findAll(List.of(orderId)))
            .willReturn(List.of(new PickingSnapshot(orderId, status, "KR", List.of(new PickingSnapshot.Line(10, 2, false)))));
    }

    private static long createdId(MvcTestResult result) {
        assertThat(result).hasStatus(201);
        String location = result.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).startsWith(PickingBatchAdminController.PATH + "/");
        return Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
    }

    private MvcTestResult create(long orderId) {
        return post(PickingBatchAdminController.PATH, """
            {"orderIds":["%d"]}
            """.formatted(orderId));
    }

    private MvcTestResult detail(long batchId) {
        return mvc.get().uri(PickingBatchAdminController.PATH + "/{id}", batchId).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
    }

    private MvcTestResult check(long batchId, long orderId) {
        return post(PickingBatchAdminController.PATH + "/%d/orders/%d/checks".formatted(batchId, orderId), """
            {"quantities":{"10":2}}
            """);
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
