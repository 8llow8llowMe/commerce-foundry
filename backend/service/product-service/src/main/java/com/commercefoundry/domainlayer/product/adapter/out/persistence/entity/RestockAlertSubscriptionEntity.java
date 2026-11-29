package com.commercefoundry.domainlayer.product.adapter.out.persistence.entity;

import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 고객 재입고 알림 신청. 유니크 키가 회원 × SKU 신청을 하나로 막고(동시 신청 경합 포함), {@code sku_id} 인덱스는 재입고 때 신청자를 읽는 데 쓴다.
 * 개인정보(이름 · 연락처 · 이메일)는 저장하지 않는다.
 */
@Entity
@Table(
    name = "restock_alert_subscription",
    comment = "고객 재입고 알림 신청 (회원 × SKU 하나)",
    uniqueConstraints = @UniqueConstraint(name = "uk_restock_alert_subscription_member_id_sku_id", columnNames = {"member_id", "sku_id"}),
    indexes = @Index(name = "idx_restock_alert_subscription_sku_id", columnList = "sku_id")
)
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class RestockAlertSubscriptionEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "id", comment = "재입고 알림 신청 아이디 (Snowflake)")
    private Long id;

    @Column(name = "member_id", nullable = false, comment = "신청한 회원 아이디 (외부 FK: auth-service 회원 id)")
    private Long memberId;

    @Column(name = "sku_id", nullable = false, comment = "SKU 아이디 (FK: sku.id)")
    private Long skuId;

    /** 생성 시각은 최초 INSERT 때 감사 리스너가 채운다 — 비어 있으면 아직 저장하지 않은 행이다. */
    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
