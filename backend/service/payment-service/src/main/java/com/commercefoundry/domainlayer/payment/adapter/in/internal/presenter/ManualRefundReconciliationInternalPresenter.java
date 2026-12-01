package com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.ManualRefundReconciliationResponse;
import com.commercefoundry.domainlayer.payment.application.info.ManualRefundReconciliationInfo;
import org.springframework.stereotype.Component;

@Component
public class ManualRefundReconciliationInternalPresenter {

    public ManualRefundReconciliationResponse toResponse(ManualRefundReconciliationInfo info) {
        var items = info.items().stream()
            .map(item -> new ManualRefundReconciliationResponse.Candidate(
                Long.toString(item.claimId()), Long.toString(item.paymentId()), item.status().name()))
            .toList();
        Long next = info.nextAfterClaimId();
        return new ManualRefundReconciliationResponse(Long.toString(info.upperClaimId()), items, next == null ? null : next.toString());
    }
}
