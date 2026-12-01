package com.commercefoundry.domainlayer.payment.application.port.out.query;

import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;

public record ManualRefundCandidateQueryResult(Long claimId, Long paymentId, PaymentCancel.Status status) {
}
