package com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentApprovalOutcomeResponse;
import com.commercefoundry.domainlayer.paymentobservation.application.info.PaymentApprovalOutcomeInfo;
import org.springframework.stereotype.Component;

@Component
public class PaymentApprovalOutcomeInternalPresenter {

    public PaymentApprovalOutcomeResponse toResponse(PaymentApprovalOutcomeInfo info) {
        return new PaymentApprovalOutcomeResponse(info.currencies().stream().map(outcome -> new PaymentApprovalOutcomeResponse.CurrencyOutcome(
            outcome.currency().name(), outcome.failedOrderCount(), outcome.approvedOrderCount(), outcome.lastFailedAttemptAt())).toList());
    }
}
