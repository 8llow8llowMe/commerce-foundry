package com.commercefoundry.domainlayer.product.adapter.out.persistence.entity;

import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.domain.Persistable;

/**
 * 정책 쓰기는 SKU 행 잠금 뒤에만 수행한다. 재고 행과 분리해 선점·조정 CAS에 관여하지 않는다.
 *
 * <p>{@code velocity_threshold_enabled} 는 DDL 기본값 false 를 둔다({@code @ColumnDefault}) — 기존 행이 있는 테이블에 not null 컬럼을 더할 때
 * 기존 정책이 고정 기준 그대로(opt-in 아님)로 채워진다. 애플리케이션은 언제나 값을 넣는다.
 */
@Entity
@Table(name = "stock_alert_policy", comment = "SKU별 품절 임박 기준. 행이 없으면 점검 제외",
    check = @CheckConstraint(name = "ck_stock_alert_policy_threshold_quantity_non_negative", constraint = "threshold_quantity >= 0"))
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class StockAlertPolicyEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "sku_id", comment = "SKU 아이디 (PK · FK: sku.id)")
    private Long skuId;

    @Column(name = "threshold_quantity", nullable = false, comment = "품절 임박 기준 판매 가능 수량 (0 이상, 이하일 때 대상)")
    private long thresholdQuantity;

    @ColumnDefault("false")
    @Column(name = "velocity_threshold_enabled", nullable = false,
        comment = "판매 속도 기준 opt-in. 켜면 적용 기준 = max(고정 기준, 신선한 재주문 추천 스냅숏의 재주문 시점 수량)")
    private boolean velocityThresholdEnabled;

    @Override
    public Long getId() {
        return skuId;
    }

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
