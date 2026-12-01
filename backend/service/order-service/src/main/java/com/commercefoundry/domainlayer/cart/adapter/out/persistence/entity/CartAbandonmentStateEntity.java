package com.commercefoundry.domainlayer.cart.adapter.out.persistence.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
    name = "cart_abandonment_state",
    comment = "회원 장바구니 이탈 판정 회차",
    indexes = @Index(
        name = "idx_cart_abandonment_state_trigger_checkout_activity_member",
        columnList = "trigger_recorded_at, checkout_invalidated_at, last_activity_at, member_id"
    ),
    check = @CheckConstraint(
        name = "ck_cart_abandonment_state_member_id_trigger_recorded_at",
        constraint = "member_id > 0 and (trigger_recorded_at is null or trigger_recorded_at >= last_activity_at)"
    )
)
public class CartAbandonmentStateEntity {

    @Id
    @Column(name = "member_id", comment = "회원 아이디 (외부 FK: auth-service member.id)")
    private Long memberId;

    @Column(name = "generation", nullable = false, comment = "장바구니 변경 회차의 불투명 식별자")
    private UUID generation;

    @Column(name = "last_activity_at", nullable = false, comment = "회차가 시작된 장바구니 변경 시각")
    private Instant lastActivityAt;

    @Column(name = "trigger_recorded_at", comment = "현재 회차의 outbox 기록 시각 (미기록이면 null)")
    private Instant triggerRecordedAt;

    @Column(name = "checkout_invalidated_at", comment = "현재 회차의 주문 생성에 따른 중단 시각")
    private Instant checkoutInvalidatedAt;

    public void invalidateByCheckout(Instant now) {
        checkoutInvalidatedAt = now;
    }

    public void rotateGeneration(UUID generation, Instant activityAt) {
        this.generation = generation;
        lastActivityAt = activityAt;
        triggerRecordedAt = null;
        checkoutInvalidatedAt = null;
    }

    public boolean recordTrigger(Instant recordedAt) {
        if (triggerRecordedAt != null) {
            return false;
        }
        triggerRecordedAt = recordedAt;
        return true;
    }
}
