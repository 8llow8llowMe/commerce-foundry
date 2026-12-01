package com.commercefoundry.domainlayer.payment.application.port.in;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.ManualRefundReconciliationResponse;

public interface ManualRefundReconciliationInternalUseCase {

    ManualRefundReconciliationResponse candidates(long afterClaimId, Long upperClaimId, int size);
}
