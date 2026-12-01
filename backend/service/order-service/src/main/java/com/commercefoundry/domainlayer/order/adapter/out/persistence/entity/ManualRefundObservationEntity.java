package com.commercefoundry.domainlayer.order.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.SourceStatus;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservation;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "manual_refund_observation",
    indexes = @Index(name = "idx_manual_refund_observation_visible_claim_id", columnList = "visible, claim_id"),
    check = {
        @CheckConstraint(name = "ck_manual_refund_observation_identifiers",
            constraint = "claim_id > 0 and payment_id > 0 and (order_id is null or order_id > 0)"),
        @CheckConstraint(name = "ck_manual_refund_observation_time", constraint = "first_observed_at <= last_observed_at")
    })
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ManualRefundObservationEntity {

    @Id
    @Column(comment = "결제 원장 클레임 아이디 (외부 FK: payment-service payment_cancel.claim_id)")
    private Long claimId;

    @Column(nullable = false, comment = "결제 아이디 (외부 FK: payment-service payment.id)")
    private Long paymentId;

    @Column(comment = "연결이 확인된 주문 아이디 (FK: orders.id)")
    private Long orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private SourceStatus sourceStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private ManualRefundObservationReason reason;

    @Column(nullable = false)
    private Instant firstObservedAt;

    @Column(nullable = false)
    private Instant lastObservedAt;

    @Column(nullable = false)
    private boolean visible;

    public static ManualRefundObservationEntity from(ManualRefundObservation observation) {
        var entity = new ManualRefundObservationEntity();
        entity.claimId = observation.claimId();
        entity.observe(observation);
        return entity;
    }

    public void observe(ManualRefundObservation observation) {
        paymentId = observation.paymentId();
        orderId = observation.orderId();
        sourceStatus = observation.sourceStatus();
        reason = observation.reason();
        firstObservedAt = observation.firstObservedAt();
        lastObservedAt = observation.lastObservedAt();
        visible = observation.visible();
    }

    public ManualRefundObservation toDomain() {
        return new ManualRefundObservation(claimId, paymentId, orderId, sourceStatus, reason, firstObservedAt, lastObservedAt, visible);
    }
}
