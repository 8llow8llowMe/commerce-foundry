package com.commercefoundry.domainlayer.picking.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.picking.adapter.out.persistence.entity.PickingOrderEntity;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface PickingOrderRepository extends JpaRepository<PickingOrderEntity, Long> {

    /** {@code uk_picking_order_batch_id_order_id} 로 묶음의 대상 · 제외 주문을 읽는다. */
    List<PickingOrderEntity> findAllByBatchIdOrderByOrderIdAsc(long batchId);

    /** {@code uk_picking_order_open_order_id} 로 주문을 점유한 열린 묶음의 대상 행을 읽는다 — 주문당 많아야 한 행이다. */
    List<PickingOrderEntity> findAllByOpenOrderIdIn(Collection<Long> openOrderIds);

    /**
     * 닫은 묶음의 점유를 푼다 — 그 묶음에서 아직 점유 중인 대상 행만 {@code open_order_id} 를 비운다(밀린 레거시 행 · 제외 행은 원래 null 이라 바뀌지 않는다).
     * 묶음 행의 버전 비교 갱신 뒤 같은 트랜잭션에서 부른다. bulk UPDATE 라 감사 리스너를 거치지 않아 수정 시각을 인자로 받는다({@code coding-conventions.md} §9-5).
     * 앞서 읽은 엔티티는 이 호출 뒤 분리되므로 다시 쓰지 않는다.
     *
     * @return 점유를 푼 행 수
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update PickingOrderEntity o set o.openOrderId = null, o.updatedAt = :updatedAt where o.batchId = :batchId and o.openOrderId in :orderIds")
    int releaseOpenOrders(long batchId, Collection<Long> orderIds, Instant updatedAt);
}
