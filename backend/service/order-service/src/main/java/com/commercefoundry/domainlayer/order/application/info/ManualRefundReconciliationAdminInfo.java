package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import java.time.Instant;

public record ManualRefundReconciliationAdminInfo(
    long claimId, long paymentId, Long orderId, ManualRefundObservationReason reason, Instant firstObservedAt, Instant lastObservedAt
) {
}
