package com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Category;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.State;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.EnumMap;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "manual_refund_alert_state", comment = "수동 환불 대사 알림의 수락 워터마크", check = {
    @CheckConstraint(name = "ck_manual_refund_alert_state_singleton", constraint = "id = 1"),
    @CheckConstraint(name = "ck_manual_refund_alert_state_generation", constraint = "last_generation > 0"),
    @CheckConstraint(name = "ck_manual_refund_alert_state_chronology", constraint =
        "last_observed_at <= last_accepted_local_at "
            + "and (permanent_alert_at is null or permanent_alert_at <= last_accepted_local_at) "
            + "and (restoration_alert_at is null or restoration_alert_at <= last_accepted_local_at) "
            + "and (cleanup_alert_at is null or cleanup_alert_at <= last_accepted_local_at)")
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ManualRefundAlertStateEntity extends BaseEntity {
    public static final short ID = 1;

    @Id
    @Column(comment = "대사 알림 상태의 고정 키")
    private short id;
    @Column(nullable = false, comment = "마지막 수락 원천 조회 시각")
    private Instant lastObservedAt;
    @Column(nullable = false, comment = "마지막 수락 원천 스캔 세대")
    private long lastGeneration;
    @Column(nullable = false, comment = "마지막 수락 로컬 시각")
    private Instant lastAcceptedLocalAt;
    @Column(comment = "영구 불일치의 마지막 알림 시각")
    private Instant permanentAlertAt;
    @Column(comment = "재고 복원 실패의 마지막 알림 시각")
    private Instant restorationAlertAt;
    @Column(comment = "주문 정리 실패의 마지막 알림 시각")
    private Instant cleanupAlertAt;
    @Version
    @Column(nullable = false, comment = "낙관적 락 버전")
    private Long version;

    public ManualRefundAlertStateEntity(State state) {
        id = ID;
        accept(state);
    }

    public void accept(State state) {
        lastObservedAt = state.lastObservedAt();
        lastGeneration = state.lastGeneration();
        lastAcceptedLocalAt = state.lastAcceptedLocalAt();
        permanentAlertAt = state.lastAlertAt().get(Category.PERMANENT_DIVERGENCE);
        restorationAlertAt = state.lastAlertAt().get(Category.RESTORATION_FAILED);
        cleanupAlertAt = state.lastAlertAt().get(Category.ORDER_CLEANUP_FAILED);
    }

    public State toDomain() {
        var alerts = new EnumMap<Category, Instant>(Category.class);
        if (permanentAlertAt != null) {
            alerts.put(Category.PERMANENT_DIVERGENCE, permanentAlertAt);
        }
        if (restorationAlertAt != null) {
            alerts.put(Category.RESTORATION_FAILED, restorationAlertAt);
        }
        if (cleanupAlertAt != null) {
            alerts.put(Category.ORDER_CLEANUP_FAILED, cleanupAlertAt);
        }
        return new State(lastObservedAt, lastGeneration, lastAcceptedLocalAt, alerts);
    }
}
