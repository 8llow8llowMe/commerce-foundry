package com.commercefoundry.domainlayer.product.adapter.out.persistence.entity;

import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/** 재주문 추천 스냅숏의 단일 상태 행. 재계산은 이 행을 NOWAIT 로 잠그고 계산 시각이 엄격히 늘 때만 스냅숏을 교체한다. */
@Entity
@Table(name = "reorder_snapshot_state", comment = "재주문 추천 스냅숏 상태 (단일 행)",
    check = {
        @CheckConstraint(name = "ck_reorder_snapshot_state_name", constraint = "name = 'DEFAULT'"),
        @CheckConstraint(name = "ck_reorder_snapshot_state_settings",
            constraint = "sales_window_days >= 14 and sales_window_days <= 365 and safety_days >= 0 and cover_days >= 1 and sku_count >= 0"
                + " and (default_lead_time_days is null or (default_lead_time_days >= 1 and default_lead_time_days <= 365))")
    })
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ReorderSnapshotStateEntity extends BaseEntity implements Persistable<String> {

    public static final String DEFAULT_NAME = "DEFAULT";

    @Id
    @Column(name = "name", length = 20, comment = "상태 행 이름 (DEFAULT 하나)")
    private String name;

    @Column(name = "calculated_at", nullable = false, comment = "스냅숏 계산 기준 시각 (엄격 증가)")
    private Instant calculatedAt;

    @Column(name = "sales_window_days", nullable = false, comment = "계산에 쓴 판매 기간(일)")
    private int salesWindowDays;

    @Column(name = "default_lead_time_days", comment = "계산에 쓴 기본 납기(일). 없으면 null")
    private Integer defaultLeadTimeDays;

    @Column(name = "safety_days", nullable = false, comment = "계산에 쓴 안전 일수")
    private int safetyDays;

    @Column(name = "cover_days", nullable = false, comment = "계산에 쓴 보충 주기(일)")
    private int coverDays;

    @Column(name = "sku_count", nullable = false, comment = "스냅숏 행 수")
    private int skuCount;

    @Override
    public String getId() {
        return name;
    }

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
