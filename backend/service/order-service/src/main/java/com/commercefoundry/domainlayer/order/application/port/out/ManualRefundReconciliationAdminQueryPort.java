package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import java.time.Instant;
import org.springframework.data.domain.Page;

public interface ManualRefundReconciliationAdminQueryPort {
    Page<Observation> findVisible(int page, int size);

    record Observation(long claimId, long paymentId, Long orderId, ManualRefundObservationReason reason, Instant firstObservedAt, Instant lastObservedAt) {
    }
}
