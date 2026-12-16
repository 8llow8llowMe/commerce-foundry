package com.commercefoundry.domainlayer.picking.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.picking.adapter.out.persistence.repository.PickingBatchRepository;
import com.commercefoundry.domainlayer.picking.adapter.out.persistence.repository.PickingCheckRepository;
import com.commercefoundry.domainlayer.picking.adapter.out.persistence.repository.PickingItemRepository;
import com.commercefoundry.domainlayer.picking.adapter.out.persistence.repository.PickingOrderRepository;
import com.commercefoundry.domainlayer.picking.application.mapper.PickingMapperImpl;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheck;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheckSubmission;
import com.commercefoundry.domainlayer.picking.domain.model.PickingExclusion;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSelection;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import com.commercefoundry.domainlayer.shipment.adapter.out.persistence.ShipmentRepositoryAdapter;
import com.commercefoundry.domainlayer.shipment.application.mapper.ShipmentMapperImpl;
import com.commercefoundry.domainlayer.shipment.application.port.out.ShipmentRepositoryPort;
import com.commercefoundry.domainlayer.shipment.domain.model.CarrierCode;
import com.commercefoundry.domainlayer.shipment.domain.model.Shipment;
import com.commercefoundry.domainlayer.shipment.domain.model.ShipmentStatusHistory;
import com.commercefoundry.global.config.DeliveryServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.ConstraintViolations;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.ShippingScope;
import com.commercefoundry.support.DeliveryRepositoryPostgres;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 출고 묶음 영속성 어댑터를 실제 PostgreSQL 에 질의해 본다 — 파생 쿼리 · 버전 비교 merge · 제외 주문 왕복 · check 제약은 컴파일로 검증되지 않는다
 * ({@code coding-conventions.md} §9-5). 스키마는 DDL 스냅숏을 init script 로 적용하고 {@code ddl-auto=validate} 로 엔티티와 대조한다.
 * Docker 없는 로컬은 건너뛰고, CI 에서는 Docker 가 없으면 실패한다 ({@link EnabledWithDockerOrOnCi}).
 */
@DataJpaTest
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=delivery",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
@Import({QuerydslConfigurer.class, DeliveryServiceFeaturesConfig.class, ShipmentRepositoryAdapter.class, ShipmentMapperImpl.class})
class PickingBatchRepositoryAdapterTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = DeliveryRepositoryPostgres.instance();

    @Autowired
    private PickingBatchRepository pickingBatchRepository;

    @Autowired
    private PickingOrderRepository pickingOrderRepository;

    @Autowired
    private PickingItemRepository pickingItemRepository;

    @Autowired
    private PickingCheckRepository pickingCheckRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ShipmentRepositoryPort shipments;

    private static final Instant CLOSED_AT = Instant.parse("2026-12-16T05:10:00.123456Z");

    private PickingBatchRepositoryAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new PickingBatchRepositoryAdapter(pickingBatchRepository, pickingOrderRepository, pickingItemRepository, pickingCheckRepository,
            new PickingMapperImpl(), new SnowflakeIdGenerator(1, 1));
    }

    /** 대상 100(옵션 10 을 2 + 3 줄) · 200(옵션 10 · 20), 제외 300(해외) · 400(없음). */
    private PickingBatch created(long batchId) {
        PickingSnapshot first = new PickingSnapshot(100, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false), new PickingSnapshot.Line(10, 3, false)));
        PickingSnapshot second = new PickingSnapshot(200, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false), new PickingSnapshot.Line(20, 4, false)));
        PickingSnapshot overseas = new PickingSnapshot(300, "PREPARING", "US", first.lines());
        PickingSelection selection = PickingSelection.judge(List.of(100L, 200L, 300L, 400L), List.of(first, second, overseas));
        PickingBatch saved = adapter.insert(PickingBatch.create(batchId, selection));
        entityManager.clear();
        return saved;
    }

    @Test
    @DisplayName("묶음 · 대상 · 제외 사유 · 옵션별 수량을 저장하고 그대로 읽는다")
    void roundTrip() {
        PickingBatch saved = created(1);

        PickingBatch loaded = adapter.findById(1).orElseThrow();

        assertThat(saved.version()).isNotNull();
        assertThat(loaded.version()).isEqualTo(saved.version());
        assertThat(loaded.orders()).extracting(PickingSnapshot::orderId).containsExactly(100L, 200L);
        assertThat(loaded.orders().getFirst().quantities()).isEqualTo(Map.of(10L, 5L));
        assertThat(loaded.pickingQuantities()).isEqualTo(Map.of(10L, 6L, 20L, 4L));
        assertThat(loaded.exclusions()).containsExactly(
            new PickingExclusion(300, PickingExclusion.Reason.OVERSEAS_SHIPPING), new PickingExclusion(400, PickingExclusion.Reason.ORDER_NOT_FOUND));
        assertThat(pickingItemRepository.findAllByBatchIdOrderByOrderIdAscSkuIdAsc(1)).hasSize(3);
        assertThat(adapter.findById(999)).isEmpty();
    }

    @Test
    @DisplayName("검수 기록을 순번대로 더하고 버전을 올린다 — 실패 기록도 남는다")
    void addsChecks() {
        PickingBatch saved = created(2);

        PickingBatch failed = adapter.addCheck(adapter.findById(2).orElseThrow().check(100, Map.of(10L, 1L)));
        PickingBatch passed = adapter.addCheck(failed.check(100, Map.of(10L, 5L)));
        entityManager.clear();
        PickingBatch loaded = adapter.findById(2).orElseThrow();

        assertThat(loaded.version()).isEqualTo(passed.version()).isGreaterThan(saved.version());
        assertThat(loaded.checks()).extracting(PickingCheck::failure).containsExactly(PickingCheck.Failure.SHORTAGE, PickingCheck.Failure.NONE);
        assertThat(loaded.checked(100)).isTrue();
        assertThat(loaded.check(100, Map.of(10L, 5L))).as("같은 수량 재요청은 기록을 더하지 않는다").isSameAs(loaded);
        assertThat(pickingCheckRepository.findAllByBatchIdOrderByAttemptNoAsc(2)).extracting(check -> check.getAttemptNo()).containsExactly(1, 2);
        assertThat(pickingBatchRepository.findById(2L).orElseThrow().getCheckCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("미등록 바코드 검수 실패를 PostgreSQL에 저장하고 재조회한다")
    void persistsUnknownBarcodeFailure() {
        PickingBatch saved = created(4);
        var submission = new PickingCheckSubmission(Map.of(10L, 5L), Map.of("unregistered", 1L));
        adapter.addCheck(saved.checkSubmission(100, submission));
        entityManager.clear();

        PickingBatch loaded = adapter.findById(4).orElseThrow();
        assertThat(loaded.checks()).singleElement().satisfies(check -> {
            assertThat(check.failure()).isEqualTo(PickingCheck.Failure.UNKNOWN_BARCODE);
            assertThat(check.submittedSkuKey()).isEqualTo("10:5");
            assertThat(check.quantitiesKey()).doesNotContain("unregistered");
        });
        assertThat(loaded.checked(100)).isFalse();
        assertThat(loaded.checkSubmission(100, submission)).isSameAs(loaded);
    }

    @ParameterizedTest(name = "송장 ID={0}, 주문 반영={1}")
    @CsvSource(value = {"NULL, NULL", "74251, false", "74251, true"}, nullValues = "NULL")
    @DisplayName("기존 대상 중복은 묶음별 검수와 주문 단위 송장 근거를 함께 읽어도 행을 합치지 않는다 — 이행 뒤 점유는 최신 묶음만 갖는다")
    void observesLegacyDuplicatesWithIndependentInspectionAndShipmentEvidence(Long shipmentId, Boolean orderSynced) {
        long duplicateOrderId = 74201;
        long neighboringOrderId = 74202;
        long inspectedBatchId = 74211;
        long otherBatchId = 74212;
        long exclusionBatchId = 74213;
        var duplicate = new PickingSnapshot(duplicateOrderId, "PREPARING", "KR",
            List.of(new PickingSnapshot.Line(10, 2, false), new PickingSnapshot.Line(20, 3, false)));
        var neighboring = new PickingSnapshot(neighboringOrderId, "PREPARING", "KR", List.of(new PickingSnapshot.Line(30, 1, false)));
        var another = new PickingSnapshot(74203, "PREPARING", "KR", List.of(new PickingSnapshot.Line(30, 1, false)));

        PickingBatch inspected = adapter.insert(PickingBatch.create(inspectedBatchId, new PickingSelection(List.of(duplicate), List.of())));
        inspected = adapter.addCheck(inspected.check(duplicateOrderId, Map.of(10L, 1L, 20L, 3L)));
        inspected = adapter.addCheck(inspected.check(duplicateOrderId, Map.of(10L, 2L, 20L, 3L)));
        adapter.addCheck(inspected.check(duplicateOrderId, Map.of(10L, 3L, 20L, 3L)));
        // #742 이전 중복의 이행 결과를 만든다 — backfill 은 최신 묶음에만 점유를 주므로 앞선 묶음의 점유를 비운 뒤 같은 주문을 다시 담는다
        assertThat(jdbc.update("update delivery.picking_order set open_order_id = null where batch_id = ?", inspectedBatchId)).isEqualTo(1);

        PickingBatch other = adapter.insert(PickingBatch.create(otherBatchId, new PickingSelection(List.of(duplicate, neighboring), List.of())));
        other = adapter.addCheck(other.check(duplicateOrderId, Map.of(10L, 2L)));
        adapter.addCheck(other.check(neighboringOrderId, Map.of(30L, 1L)));

        List<PickingExclusion> exclusions = List.of(new PickingExclusion(duplicateOrderId, PickingExclusion.Reason.ALREADY_SHIPPED),
            new PickingExclusion(neighboringOrderId, PickingExclusion.Reason.CANCELED_OR_EXPIRED));
        adapter.insert(PickingBatch.create(exclusionBatchId, new PickingSelection(List.of(another), exclusions)));

        if (shipmentId != null) {
            Shipment saved = shipments.insert(Shipment.register(shipmentId, duplicateOrderId, CarrierCode.LOTTE, "SYNTH-742-LEGACY",
                Instant.parse("2026-11-02T00:00:00Z")));
            shipments.insertHistory(ShipmentStatusHistory.registered(74261, saved.id(), 9L));
            if (Boolean.TRUE.equals(orderSynced)) {
                shipments.update(saved.markOrderSynced(7L, ShippingScope.DOMESTIC));
            }
        }
        entityManager.clear();

        String shipmentStatus = shipmentId == null ? null : "SHIPPED";
        long shipmentHistoryCount = shipmentId == null ? 0 : 1;
        assertThat(observeDuplicateTargets()).containsExactly(
            new DuplicateTarget(duplicateOrderId, inspectedBatchId, "PREPARING", BigDecimal.valueOf(5), 3, true, shipmentId, shipmentStatus, orderSynced, shipmentHistoryCount),
            new DuplicateTarget(duplicateOrderId, otherBatchId, "PREPARING", BigDecimal.valueOf(5), 1, false, shipmentId, shipmentStatus, orderSynced, shipmentHistoryCount));

        PickingBatch completed = adapter.findById(inspectedBatchId).orElseThrow();
        assertThat(completed.inspectionComplete()).isTrue();
        assertThat(completed.checks()).extracting(PickingCheck::failure)
            .containsExactly(PickingCheck.Failure.SHORTAGE, PickingCheck.Failure.NONE, PickingCheck.Failure.ALREADY_CHECKED);
        PickingBatch incomplete = adapter.findById(otherBatchId).orElseThrow();
        assertThat(incomplete.inspectionComplete()).isFalse();
        assertThat(incomplete.checked(neighboringOrderId)).isTrue();
        assertThat(adapter.findById(exclusionBatchId).orElseThrow().exclusions()).containsExactlyElementsOf(exclusions);
        assertThat(shipments.findByOrderId(duplicateOrderId).map(Shipment::id)).isEqualTo(Optional.ofNullable(shipmentId));
        assertThat(adapter.findHoldingBatchIds(List.of(duplicateOrderId, neighboringOrderId, 74203L)))
            .as("중복 주문은 최신 묶음만 점유하고 제외 행은 점유하지 않는다")
            .isEqualTo(Map.of(duplicateOrderId, otherBatchId, neighboringOrderId, otherBatchId, 74203L, exclusionBatchId));
    }

    @Test
    @DisplayName("대상 행만 주문을 점유하고(open_order_id = order_id) 제외 행은 null 이다 — 점유 조회는 주문 → 묶음이다")
    void targetRowsHoldTheirOrders() {
        created(5);

        assertThat(jdbc.queryForList("select order_id, open_order_id from delivery.picking_order where batch_id = 5 order by order_id"))
            .containsExactly(Map.of("order_id", 100L, "open_order_id", 100L), Map.of("order_id", 200L, "open_order_id", 200L),
                openOrderRow(300L), openOrderRow(400L));
        assertThat(adapter.findHoldingBatchIds(List.of(100L, 200L, 300L, 400L, 999L))).isEqualTo(Map.of(100L, 5L, 200L, 5L));
        assertThat(adapter.findHoldingBatchIds(List.of())).isEmpty();
    }

    private static Map<String, Object> openOrderRow(long orderId) {
        Map<String, Object> row = new HashMap<>();
        row.put("order_id", orderId);
        row.put("open_order_id", null);
        return row;
    }

    @Test
    @DisplayName("요청 순서와 상관없이 대상 행을 주문 아이디 오름차순으로 넣는다 — 같은 주문들을 다른 순서로 담는 생성끼리 교착하지 않게")
    void insertsTargetRowsInOrderIdOrder() {
        PickingSnapshot first = new PickingSnapshot(300, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false)));
        PickingSnapshot second = new PickingSnapshot(100, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false)));
        PickingSnapshot third = new PickingSnapshot(200, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false)));
        PickingBatch saved = adapter.insert(PickingBatch.create(6, PickingSelection.judge(List.of(300L, 100L, 200L), List.of(first, second, third))));

        // 행 아이디(Snowflake)는 만든 순서로 커지고, 어댑터는 만든 순서대로 넣는다
        assertThat(jdbc.queryForList("select order_id from delivery.picking_order where batch_id = 6 order by id", Long.class))
            .containsExactly(100L, 200L, 300L);
        assertThat(saved.orders()).as("돌려준 묶음은 요청 순서 그대로다").extracting(PickingSnapshot::orderId).containsExactly(300L, 100L, 200L);
    }

    @Test
    @DisplayName("다른 열린 묶음이 점유한 주문을 다시 담으면 점유 유일 키 위반을 낙관 충돌 신호로 바꾼다")
    void secondOpenBatchForTheSameOrderIsAContentionSignal() {
        created(7);
        PickingSnapshot again = new PickingSnapshot(200, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false)));

        assertThatThrownBy(() -> adapter.insert(PickingBatch.create(8, new PickingSelection(List.of(again), List.of()))))
            .isInstanceOf(ObjectOptimisticLockingFailureException.class)
            .satisfies(exception -> assertThat(ConstraintViolations.constraintNameOf(exception)).isEqualTo("uk_picking_order_open_order_id"));
    }

    @Test
    @DisplayName("점유와 무관한 제약 위반(묶음 안 같은 주문)은 바꾸지 않고 그대로 던진다")
    void otherConstraintViolationsAreNotConverted() {
        jdbc.update("insert into delivery.picking_order (id, created_at, updated_at, batch_id, order_id, exclusion_reason) "
            + "values (9001, now(), now(), 9, 100, 'ORDER_NOT_FOUND')");
        PickingSnapshot target = new PickingSnapshot(100, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false)));

        assertThatThrownBy(() -> adapter.insert(PickingBatch.create(9, new PickingSelection(List.of(target), List.of()))))
            .isInstanceOf(DataIntegrityViolationException.class)
            .isNotInstanceOf(OptimisticLockingFailureException.class)
            .satisfies(exception -> assertThat(ConstraintViolations.constraintNameOf(exception)).isEqualTo("uk_picking_order_batch_id_order_id"));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(textBlock = """
        제외 행의 점유, 'ORDER_NOT_FOUND', , , 100
        다른 주문의 점유, , 'PREPARING', 'KR', 101
        """)
    @DisplayName("점유는 대상 행이 자기 주문으로만 한다 — check 제약")
    void openOrderCheck(String ignoredCase, String exclusionReason, String orderStatus, String countryCode, long openOrderId) {
        assertThatThrownBy(() -> jdbc.update("insert into delivery.picking_order (id, created_at, updated_at, batch_id, order_id, order_status, "
            + "country_code, exclusion_reason, open_order_id) values (9002, now(), now(), 10, 100, ?, ?, ?, ?)", orderStatus, countryCode,
            exclusionReason, openOrderId))
            .isInstanceOf(DataIntegrityViolationException.class)
            .satisfies(exception -> assertThat(ConstraintViolations.constraintNameOf(exception)).isEqualTo("ck_picking_order_open_order_id"));
    }

    // 운영 기능과 분리된 합성 PostgreSQL 조회다. 송장은 주문 단위의 근거이며 묶음에 귀속하지 않는다.
    private List<DuplicateTarget> observeDuplicateTargets() {
        return jdbc.query("""
            with duplicate_orders as (
                select order_id
                  from delivery.picking_order
                 where exclusion_reason is null
                 group by order_id
                having count(*) > 1
            )
            select po.order_id, po.batch_id, po.order_status,
                   (select sum(pi.quantity) from delivery.picking_item pi
                     where pi.batch_id = po.batch_id and pi.order_id = po.order_id) as item_quantity,
                   (select count(*) from delivery.picking_check pc
                     where pc.batch_id = po.batch_id and pc.order_id = po.order_id) as attempts,
                   exists (select 1 from delivery.picking_check pc
                     where pc.batch_id = po.batch_id and pc.order_id = po.order_id and pc.failure = 'NONE') as inspected,
                   s.id as shipment_id, s.status as shipment_status, s.order_synced,
                   (select count(*) from delivery.shipment_status_history h where h.shipment_id = s.id) as shipment_history_count
              from delivery.picking_order po
              join duplicate_orders d on d.order_id = po.order_id
              left join delivery.shipment s on s.order_id = po.order_id
             where po.exclusion_reason is null
             order by po.order_id, po.batch_id
            """, (rs, rowNum) -> new DuplicateTarget(rs.getLong("order_id"), rs.getLong("batch_id"), rs.getString("order_status"),
            rs.getBigDecimal("item_quantity"), rs.getLong("attempts"), rs.getBoolean("inspected"), rs.getObject("shipment_id", Long.class),
            rs.getString("shipment_status"), rs.getObject("order_synced", Boolean.class), rs.getLong("shipment_history_count")));
    }

    private record DuplicateTarget(long orderId, long batchId, String orderSnapshotStatus, BigDecimal itemQuantity, long attempts, boolean inspected,
        Long shipmentId, String shipmentStatus, Boolean orderSynced, long shipmentHistoryCount) {
    }

    @Test
    @DisplayName("같은 버전에서 갈라진 두 검수 중 뒤의 것은 버전 충돌이다 — 기록이 중복되거나 앞선 갱신이 사라지지 않는다")
    void concurrentChecksConflict() {
        created(3);
        PickingBatch readByA = adapter.findById(3).orElseThrow();
        PickingBatch readByB = adapter.findById(3).orElseThrow();

        adapter.addCheck(readByA.check(100, Map.of(10L, 5L)));
        entityManager.clear();

        assertThatThrownBy(() -> adapter.addCheck(readByB.check(200, Map.of(10L, 1L, 20L, 4L))))
            .isInstanceOf(ObjectOptimisticLockingFailureException.class);
        assertThat(pickingCheckRepository.findAllByBatchIdOrderByAttemptNoAsc(3)).singleElement()
            .satisfies(check -> assertThat(check.getOrderId()).isEqualTo(100L));
    }

    @Test
    @DisplayName("닫기는 머리 행에 닫은 시각을 남기고 버전을 올린 뒤 이 묶음의 점유만 같은 시각으로 푼다 — 검수 기록 · 제외 행 · 다른 묶음은 그대로다")
    void closeReleasesOnlyThisBatch() {
        created(11);
        PickingSnapshot neighbor = new PickingSnapshot(500, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false)));
        adapter.insert(PickingBatch.create(12, new PickingSelection(List.of(neighbor), List.of())));
        PickingBatch checked = adapter.addCheck(adapter.findById(11).orElseThrow().check(100, Map.of(10L, 5L)));
        entityManager.clear();
        Map<Long, Instant> untouched = updatedAt("select order_id, updated_at from delivery.picking_order where batch_id = 11 and exclusion_reason is not null");

        PickingBatch closed = adapter.close(checked.close(CLOSED_AT));
        entityManager.clear();

        assertThat(closed.version()).isEqualTo(checked.version() + 1);
        assertThat(jdbc.queryForObject("select closed_at from delivery.picking_batch where id = 11", OffsetDateTime.class).toInstant()).isEqualTo(CLOSED_AT);
        assertThat(jdbc.queryForList("select open_order_id from delivery.picking_order where batch_id = 11", Long.class)).containsOnlyNulls().hasSize(4);
        assertThat(updatedAt("select order_id, updated_at from delivery.picking_order where batch_id = 11 and exclusion_reason is null"))
            .isEqualTo(Map.of(100L, CLOSED_AT, 200L, CLOSED_AT));
        assertThat(updatedAt("select order_id, updated_at from delivery.picking_order where batch_id = 11 and exclusion_reason is not null"))
            .isEqualTo(untouched);
        assertThat(adapter.findHoldingBatchIds(List.of(100L, 200L, 500L))).isEqualTo(Map.of(500L, 12L));

        PickingBatch loaded = adapter.findById(11).orElseThrow();
        assertThat(loaded.closed()).isTrue();
        assertThat(loaded.closedAt()).isEqualTo(CLOSED_AT);
        assertThat(loaded.version()).isEqualTo(closed.version());
        assertThat(loaded.heldOrderIds()).isEmpty();
        assertThat(loaded.checks()).singleElement().satisfies(check -> assertThat(check.orderId()).isEqualTo(100L));
        assertThat(loaded.close(CLOSED_AT.plusSeconds(60))).as("닫힌 묶음은 다시 닫아도 그대로다").isSameAs(loaded);

        // 풀린 주문은 새 묶음이 다시 점유한다
        PickingSnapshot again = new PickingSnapshot(100, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false)));
        adapter.insert(PickingBatch.create(13, new PickingSelection(List.of(again), List.of())));
        assertThat(adapter.findHoldingBatchIds(List.of(100L))).isEqualTo(Map.of(100L, 13L));
    }

    @Test
    @DisplayName("같은 버전에서 갈라진 검수와 닫기 중 뒤의 닫기는 버전 충돌이다 — 닫힌 시각도 점유 해제도 남지 않는다")
    void staleCloseConflicts() {
        created(14);
        PickingBatch readByCheck = adapter.findById(14).orElseThrow();
        PickingBatch readByClose = adapter.findById(14).orElseThrow();

        adapter.addCheck(readByCheck.check(100, Map.of(10L, 5L)));
        entityManager.clear();

        assertThatThrownBy(() -> adapter.close(readByClose.close(CLOSED_AT))).isInstanceOf(ObjectOptimisticLockingFailureException.class);
        assertThat(jdbc.queryForObject("select closed_at from delivery.picking_batch where id = 14", OffsetDateTime.class)).isNull();
        assertThat(jdbc.queryForList("select open_order_id from delivery.picking_order where batch_id = 14 and exclusion_reason is null", Long.class))
            .containsExactlyInAnyOrder(100L, 200L);
    }

    @Test
    @DisplayName("점유는 대상 행의 open_order_id 로 읽는다 — 밀린 행은 점유하지 않는 대상이다. 닫힌 묶음은 새로 넣지 않고 버전 없는 묶음은 닫지 않는다")
    void readsHoldingFromTargetRows() {
        PickingBatch saved = created(15);
        assertThat(jdbc.update("update delivery.picking_order set open_order_id = null where batch_id = 15 and order_id = 200")).isEqualTo(1);
        entityManager.clear();

        PickingBatch loaded = adapter.findById(15).orElseThrow();

        assertThat(loaded.heldOrderIds()).containsExactly(100L);
        assertThat(loaded.holds(200)).isFalse();
        assertThatThrownBy(() -> adapter.insert(saved.withVersion(null).close(CLOSED_AT))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> adapter.close(saved.withVersion(null).close(CLOSED_AT))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("점유 행과 밀린 행이 섞인 묶음을 닫으면 점유 행만 null · 닫은 시각으로 바뀌고 밀린 행은 updated_at 까지 그대로다")
    void closeTouchesOnlyHeldRows() {
        created(16);
        assertThat(jdbc.update("update delivery.picking_order set open_order_id = null where batch_id = 16 and order_id = 200")).isEqualTo(1);
        Map<Long, Instant> before = updatedAt("select order_id, updated_at from delivery.picking_order where batch_id = 16");
        entityManager.clear();

        adapter.close(adapter.findById(16).orElseThrow().close(CLOSED_AT));
        entityManager.clear();

        Map<Long, Instant> after = updatedAt("select order_id, updated_at from delivery.picking_order where batch_id = 16");
        assertThat(after).containsEntry(100L, CLOSED_AT);
        assertThat(after).as("밀린 행 · 제외 행").containsEntry(200L, before.get(200L)).containsEntry(300L, before.get(300L))
            .containsEntry(400L, before.get(400L));
        assertThat(jdbc.queryForList("select open_order_id from delivery.picking_order where batch_id = 16", Long.class)).containsOnlyNulls();
    }

    @Test
    @DisplayName("닫지 않은 묶음을 닫기 저장에 넘기면 IllegalArgumentException 이고 DB 는 그대로다")
    void closeRefusesAnOpenBatch() {
        created(17);
        PickingBatch open = adapter.findById(17).orElseThrow();
        Long version = jdbc.queryForObject("select version from delivery.picking_batch where id = 17", Long.class);

        assertThatThrownBy(() -> adapter.close(open)).isInstanceOf(IllegalArgumentException.class);

        assertThat(jdbc.queryForMap("select closed_at, version from delivery.picking_batch where id = 17"))
            .containsEntry("closed_at", null).containsEntry("version", version);
        assertThat(jdbc.queryForList("select open_order_id from delivery.picking_order where batch_id = 17 and exclusion_reason is null", Long.class))
            .containsExactlyInAnyOrder(100L, 200L);
    }

    private Map<Long, Instant> updatedAt(String sql) {
        Map<Long, Instant> rows = new HashMap<>();
        jdbc.query(sql, rs -> {
            rows.put(rs.getLong("order_id"), rs.getObject("updated_at", OffsetDateTime.class).toInstant());
        });
        return rows;
    }
}
