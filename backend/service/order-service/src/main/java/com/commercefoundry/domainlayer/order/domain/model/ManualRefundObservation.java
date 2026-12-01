package com.commercefoundry.domainlayer.order.domain.model;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.SourceStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

public record ManualRefundObservation(
    long claimId,
    long paymentId,
    Long orderId,
    SourceStatus sourceStatus,
    ManualRefundObservationReason reason,
    Instant firstObservedAt,
    Instant lastObservedAt,
    boolean visible
) {

    public static ManualRefundObservation first(Decision decision, Instant now) {
        return new ManualRefundObservation(decision.claimId(), decision.paymentId(), decision.orderId(),
            decision.sourceStatus(), decision.reason(), now, now, decision.reason() != ManualRefundObservationReason.PENDING);
    }

    public ManualRefundObservation observe(Decision decision, Instant now, Duration grace) {
        Instant observedAt = now.isBefore(lastObservedAt) ? lastObservedAt : now;
        if (paymentId != decision.paymentId() || !Objects.equals(orderId, decision.orderId()) || reason != decision.reason()) {
            return first(decision, observedAt);
        }
        boolean exposed = visible || !observedAt.isBefore(firstObservedAt.plus(grace));
        return new ManualRefundObservation(claimId, paymentId, orderId, decision.sourceStatus(), reason, firstObservedAt, observedAt, exposed);
    }

    public boolean resolvedBy(Decision decision) {
        return decision.reason() == null && paymentId == decision.paymentId() && (orderId == null || orderId.equals(decision.orderId()));
    }

    /** reason의 null은 같은 결제·클레임·주문이 이미 환불 반영 완료임을 뜻한다. */
    public record Decision(long claimId, long paymentId, Long orderId, SourceStatus sourceStatus, ManualRefundObservationReason reason) {
    }
}
