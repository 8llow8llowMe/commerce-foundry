package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservation.Decision;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

public interface ManualRefundReconciliationStore {

    ManualRefundScanCursor cursor();

    boolean advance(ManualRefundScanCursor expected, ManualRefundScanCursor next);

    List<ClaimFact> findClaims(Set<Long> claimIds);

    Set<Long> findOrderIds(Set<Long> orderIds);

    void observe(List<Decision> decisions, Instant now, Duration grace);

    record ClaimFact(long claimId, long orderId, Long paymentId, Claim.Type type, Claim.Status status, String failureCode) {
    }
}
