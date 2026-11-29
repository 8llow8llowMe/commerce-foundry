package com.commercefoundry.domainlayer.product.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 재주문 추천 스냅숏 한 행(SKU 하나). 재계산마다 상태 행 잠금 안에서 전체를 지우고 다시 넣는다 — 부분 갱신하지 않는다.
 * 재고 · 주문 상태의 근거가 아니며, 계산 시각은 {@code reorder_snapshot_state} 가 갖는다.
 */
@Entity
@Table(name = "reorder_suggestion", comment = "재주문 추천 스냅숏 (SKU별, 재계산마다 전체 교체)",
    check = {
        @CheckConstraint(name = "ck_reorder_suggestion_quantities_non_negative",
            constraint = "available_quantity >= 0 and net_sold_quantity >= 0 and recent_sold_quantity >= 0 and previous_sold_quantity >= 0"),
        @CheckConstraint(name = "ck_reorder_suggestion_effective_days_range", constraint = "effective_days >= 1 and effective_days <= 365"),
        @CheckConstraint(name = "ck_reorder_suggestion_lead_time",
            constraint = "(lead_time_source = 'NONE' and lead_time_days is null and recommended_quantity is null and reorder_point_quantity is null)"
                + " or (lead_time_source <> 'NONE' and lead_time_days is not null and recommended_quantity >= 0 and reorder_point_quantity >= 0)")
    })
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ReorderSuggestionEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "sku_id", comment = "SKU 아이디 (PK · FK: sku.id)")
    private Long skuId;

    @Column(name = "available_quantity", nullable = false, comment = "계산 시점 판매 가능 수량 (재고 행 없으면 0)")
    private long availableQuantity;

    @Column(name = "net_sold_quantity", nullable = false, comment = "판매 기간 안 결제 확정 수량 − 그 선점의 결제 후 복원 수량")
    private long netSoldQuantity;

    @Column(name = "effective_days", nullable = false, comment = "속도 계산 일수 = min(판매 기간, SKU 생성 후 일수), 최소 1")
    private int effectiveDays;

    @Column(name = "days_of_cover", comment = "지금 재고로 버틸 일수. 판매가 없으면 null")
    private Long daysOfCover;

    @Column(name = "lead_time_days", comment = "계산에 쓴 납기(일). 납기가 없으면 null")
    private Integer leadTimeDays;

    @Enumerated(EnumType.STRING)
    @Column(name = "lead_time_source", nullable = false, length = 20, comment = "납기 출처 (SKU / DEFAULT / NONE)")
    private StockReorderPolicy.LeadTimeSource leadTimeSource;

    @Column(name = "incoming_quantity", comment = "계산 시점 입고 예정 수량. 모르면 null")
    private Long incomingQuantity;

    @Column(name = "reorder_point_quantity", comment = "재주문 시점 수량. 납기가 없으면 null")
    private Long reorderPointQuantity;

    @Column(name = "recommended_quantity", comment = "추천 주문 수량 (0 이상). 납기가 없으면 null")
    private Long recommendedQuantity;

    @Column(name = "recent_sold_quantity", nullable = false, comment = "최근 7일 순판매 수량 (추세 비교용)")
    private long recentSoldQuantity;

    @Column(name = "previous_sold_quantity", nullable = false, comment = "직전 7일(8~14일 전) 순판매 수량 (추세 비교용)")
    private long previousSoldQuantity;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30, comment = "추천 상태 (REORDER_NOW / LEAD_TIME_MISSING / SUFFICIENT / NO_RECENT_SALES)")
    private StockReorderPolicy.Status status;

    @Column(name = "status_rank", nullable = false, comment = "목록 정렬 순위 (상태 선언 순서, 0 이 가장 급함)")
    private int statusRank;

    @Column(name = "uncertainties", nullable = false, length = 200, comment = "불확실성 코드 쉼표 목록 (선언 순서, 없으면 빈 문자열)")
    private String uncertainties;

    @Override
    public Long getId() {
        return skuId;
    }

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
