package com.commercefoundry.domainlayer.picking.application.mapper;

import com.commercefoundry.domainlayer.picking.adapter.out.persistence.entity.PickingBatchEntity;
import com.commercefoundry.domainlayer.picking.adapter.out.persistence.entity.PickingCheckEntity;
import com.commercefoundry.domainlayer.picking.adapter.out.persistence.entity.PickingItemEntity;
import com.commercefoundry.domainlayer.picking.adapter.out.persistence.entity.PickingOrderEntity;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheck;
import com.commercefoundry.domainlayer.picking.domain.model.PickingExclusion;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

/**
 * 출고 묶음 domain ↔ 엔티티. 한 묶음이 네 테이블에 나뉘어 있어 MapStruct 자동 매핑 대신 직접 옮긴다. 자식 행 아이디(Snowflake)는 어댑터가 정해 넘긴다.
 * 저장된 대상 주문의 항목은 제작 상품이 아니다(제작 상품 주문은 제외로 저장된다) — 복원 때 {@code customOrder=false} 다.
 * 점유는 대상 행의 {@code open_order_id} 다 — 값이 있는 대상 행만 묶음이 점유한 주문이다(#742).
 */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface PickingMapper {

    default PickingBatchEntity toEntity(PickingBatch batch) {
        return PickingBatchEntity.builder().id(batch.id()).checkCount(batch.checks().size()).closedAt(batch.closedAt()).version(batch.version()).build();
    }

    /** 대상 행 — 묶음이 점유한 주문이면 {@code open_order_id = order_id}, 아니면 null 이다(새 묶음은 대상을 모두 점유한다). */
    default PickingOrderEntity toTargetEntity(long id, PickingBatch batch, PickingSnapshot order) {
        return PickingOrderEntity.builder().id(id).batchId(batch.id()).orderId(order.orderId()).openOrderId(batch.openOrderIdOf(order.orderId()))
            .orderStatus(order.status()).countryCode(order.countryCode()).build();
    }

    /** 제외 행 — 점유하지 않는다({@code open_order_id} null). */
    default PickingOrderEntity toExclusionEntity(long id, long batchId, PickingExclusion exclusion) {
        return PickingOrderEntity.builder().id(id).batchId(batchId).orderId(exclusion.orderId()).exclusionReason(exclusion.reason()).build();
    }

    default PickingItemEntity toItemEntity(long id, long batchId, long orderId, long skuId, long quantity) {
        return PickingItemEntity.builder().id(id).batchId(batchId).orderId(orderId).skuId(skuId).quantity(quantity).build();
    }

    /** @param attemptNo 묶음 안 순번 (1부터) */
    default PickingCheckEntity toCheckEntity(long id, long batchId, int attemptNo, PickingCheck check) {
        return PickingCheckEntity.builder().id(id).batchId(batchId).attemptNo(attemptNo).orderId(check.orderId())
            .quantitiesKey(check.quantitiesKey()).failure(check.failure()).build();
    }

    /**
     * 닫은 묶음에서 점유를 풀 주문 — 대상 주문 전부다. 저장소는 이 묶음의 행 가운데 아직 점유 중인 행만 푼다(밀린 레거시 행 · 제외 행은 원래 null).
     *
     * @throws IllegalArgumentException 닫히지 않았거나 아직 점유가 남은 묶음이다
     */
    default Set<Long> toReleasedOrderIds(PickingBatch closed) {
        if (!closed.closed() || !closed.heldOrderIds().isEmpty()) {
            throw new IllegalArgumentException("닫은 출고 묶음만 점유를 푼다: id=" + closed.id());
        }
        return closed.orders().stream().map(PickingSnapshot::orderId).collect(Collectors.toUnmodifiableSet());
    }

    default PickingBatch toDomain(PickingBatchEntity batch, List<PickingOrderEntity> orders, List<PickingItemEntity> items, List<PickingCheckEntity> checks) {
        Map<Long, List<PickingSnapshot.Line>> linesByOrderId = new LinkedHashMap<>();
        items.forEach(item -> linesByOrderId.computeIfAbsent(item.getOrderId(), ignored -> new ArrayList<>())
            .add(new PickingSnapshot.Line(item.getSkuId(), item.getQuantity(), false)));
        List<PickingOrderEntity> targetRows = orders.stream().filter(order -> order.getExclusionReason() == null).toList();
        List<PickingSnapshot> targets = targetRows.stream()
            .map(order -> new PickingSnapshot(order.getOrderId(), order.getOrderStatus(), order.getCountryCode(),
                linesByOrderId.getOrDefault(order.getOrderId(), List.of())))
            .toList();
        Set<Long> held = targetRows.stream().filter(order -> order.getOpenOrderId() != null).map(PickingOrderEntity::getOrderId).collect(Collectors.toSet());
        List<PickingExclusion> exclusions = orders.stream().filter(order -> order.getExclusionReason() != null)
            .map(order -> new PickingExclusion(order.getOrderId(), order.getExclusionReason()))
            .toList();
        return new PickingBatch(batch.getId(), targets, exclusions,
            checks.stream().map(check -> new PickingCheck(check.getOrderId(), check.getQuantitiesKey(), check.getFailure())).toList(),
            held, batch.getClosedAt(), batch.getVersion());
    }
}
