package com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentUnknownCandidateResponse;
import com.commercefoundry.domainlayer.paymentobservation.application.info.PaymentUnknownCandidateInfo;
import org.springframework.stereotype.Component;

@Component
public class PaymentUnknownCandidateInternalPresenter {

    public PaymentUnknownCandidateResponse toResponse(PaymentUnknownCandidateInfo info) {
        var candidates = info.candidates().stream().map(candidate -> new PaymentUnknownCandidateResponse.Candidate(
            Long.toString(candidate.paymentId()), candidate.approvalStartedAt(), candidate.unknownReason().name())).toList();
        return new PaymentUnknownCandidateResponse(candidates, info.truncated());
    }
}
