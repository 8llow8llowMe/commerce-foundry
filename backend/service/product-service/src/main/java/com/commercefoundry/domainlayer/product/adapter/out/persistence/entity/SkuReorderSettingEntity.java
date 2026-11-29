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

/** 설정 쓰기는 SKU 행 잠금 뒤에만 수행한다. 재고 행과 분리해 선점·조정 CAS에 관여하지 않는다. */
@Entity
@Table(name = "sku_reorder_setting", comment = "SKU별 재주문 추천 입력(납기 · 입고 예정 수량). 행이 없으면 기본 납기 · 입고 예정 모름",
    check = {
        @CheckConstraint(name = "ck_sku_reorder_setting_lead_time_days_range",
            constraint = "lead_time_days is null or (lead_time_days >= 1 and lead_time_days <= 365)"),
        @CheckConstraint(name = "ck_sku_reorder_setting_incoming_quantity_non_negative",
            constraint = "incoming_quantity is null or incoming_quantity >= 0"),
        @CheckConstraint(name = "ck_sku_reorder_setting_incoming_updated_at",
            constraint = "(incoming_quantity is null and incoming_updated_at is null) or (incoming_quantity is not null and incoming_updated_at is not null)"),
        @CheckConstraint(name = "ck_sku_reorder_setting_not_empty",
            constraint = "lead_time_days is not null or incoming_quantity is not null")
    })
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class SkuReorderSettingEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "sku_id", comment = "SKU 아이디 (PK · FK: sku.id)")
    private Long skuId;

    @Column(name = "lead_time_days", comment = "주문부터 입고까지 걸리는 일수 (1~365). null이면 배포 기본 납기")
    private Integer leadTimeDays;

    @Column(name = "incoming_quantity", comment = "이미 주문해 입고를 기다리는 수량 (0 이상). null이면 모름")
    private Long incomingQuantity;

    @Column(name = "incoming_updated_at", comment = "입고 예정 수량을 마지막으로 바꾼 시각. 수량이 없으면 null")
    private Instant incomingUpdatedAt;

    @Override
    public Long getId() {
        return skuId;
    }

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
