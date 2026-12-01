package com.commercefoundry.domainlayer.payment.application.info;

import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import java.util.List;

public record ManualRefundReconciliationInfo(long upperClaimId, List<Candidate> items, Long nextAfterClaimId) {

    public record Candidate(long claimId, long paymentId, PaymentCancel.Status status) {
    }
}
