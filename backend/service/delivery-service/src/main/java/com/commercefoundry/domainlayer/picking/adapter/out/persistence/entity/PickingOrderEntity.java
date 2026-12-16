package com.commercefoundry.domainlayer.picking.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.picking.domain.model.PickingExclusion;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 출고 묶음 요청에 들어온 주문 한 건 — 담은 주문(대상)과 사유와 함께 뺀 주문을 같은 테이블에 둔다. {@code exclusion_reason} 이 null 이면 대상이다.
 * 요청 주문마다 정확히 한 행이라({@code uk_picking_order_batch_id_order_id}) 대상 · 제외가 한 묶음 안에서 겹치지 않는다. 유일 키가 {@code batch_id} 로 시작해
 * 묶음별 조회 인덱스를 겸한다.
 *
 * <p><b>주문 점유 (#742)</b> — 주문을 점유한 대상 행만 {@code open_order_id = order_id} 이고({@code ck_picking_order_open_order_id}), 주문당 점유 행은 하나다
 * ({@code uk_picking_order_open_order_id}, null 은 겹쳐도 된다 — 점유 조회 인덱스를 겸한다). 새 묶음의 대상 행은 모두 점유한다. null 인 행은 제외 행,
 * 이행 backfill 에서 같은 주문의 최신 묶음에 밀린 레거시 대상 행(그 묶음은 열려 있어도 검수가 {@code DELIVERY_044} 로 막힌다), 닫은 묶음의 대상 행이다.
 * 묶음을 닫으면 머리 행의 {@code closed_at} 을 쓴 같은 트랜잭션에서 이 묶음의 점유 행을 조건부 UPDATE 로 null 로 바꾼다 — 이 엔티티는 버전이 없는 append-only 라
 * merge 하지 않는다({@code picking-batch-reentry-decision.md}). 부분 인덱스를 쓰지 않는다 — 스냅숏 · H2 와 같은 DDL 을 유지한다.
 *
 * <p>대상 행만 생성 때 주문 상태 · 배송 국가 스냅숏을 갖는다. 개인정보(받는 사람 · 주소 · 연락처) 컬럼은 두지 않는다. append-only 라 {@link Persistable} 로 persist 한다.
 */
@Entity
@Table(
    name = "picking_order",
    comment = "출고 묶음 요청 주문 — 대상과 제외(사유) 주문",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_picking_order_batch_id_order_id", columnNames = {"batch_id", "order_id"}),
        @UniqueConstraint(name = "uk_picking_order_open_order_id", columnNames = "open_order_id")
    },
    check = {
        @CheckConstraint(
            name = "ck_picking_order_target_snapshot",
            constraint = "(exclusion_reason is null and order_status is not null and country_code is not null)"
                + " or (exclusion_reason is not null and order_status is null and country_code is null)"
        ),
        @CheckConstraint(
            name = "ck_picking_order_open_order_id",
            constraint = "open_order_id is null or (exclusion_reason is null and open_order_id = order_id)"
        )
    }
)
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class PickingOrderEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "id", comment = "출고 묶음 주문 아이디 (Snowflake)")
    private Long id;

    @Column(name = "batch_id", nullable = false, comment = "출고 묶음 아이디 (FK: picking_batch.id)")
    private Long batchId;

    @Column(name = "order_id", nullable = false, comment = "주문 아이디 (외부 FK: order-service orders.id)")
    private Long orderId;

    @Column(name = "order_status", length = 32, comment = "묶음 생성 때 주문 상태 코드 — 대상 주문에만 있다")
    private String orderStatus;

    @Column(name = "country_code", length = 2, comment = "묶음 생성 때 배송 국가 코드 — 대상 주문에만 있다")
    private String countryCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "exclusion_reason", length = 32, comment = "제외 사유 (PickingExclusion.Reason). null 이면 묶음에 담은 대상 주문")
    private PickingExclusion.Reason exclusionReason;

    @Column(
        name = "open_order_id",
        comment = "점유 주문 아이디 (외부 FK: order-service orders.id) — 주문을 점유한 대상 행만 order_id 와 같고, 제외 행 · 이행 때 밀린 레거시 대상 행 · "
            + "점유를 푼 행은 null (주문당 점유 1행)"
    )
    private Long openOrderId;

    /** 생성 시각은 최초 INSERT 때 감사 리스너가 채운다 — 비어 있으면 아직 저장하지 않은 행이다. */
    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
