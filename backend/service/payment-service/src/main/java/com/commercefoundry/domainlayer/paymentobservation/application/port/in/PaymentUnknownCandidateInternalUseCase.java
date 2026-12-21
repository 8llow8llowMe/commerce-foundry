package com.commercefoundry.domainlayer.paymentobservation.application.port.in;

import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentUnknownCandidateResponse;
import java.time.Instant;

public interface PaymentUnknownCandidateInternalUseCase {

    PaymentUnknownCandidateResponse findUnknownCandidates(
        Instant fromInclusive, Instant cutoffExclusive, int limit, Instant afterApprovalStartedAt, Long afterPaymentId, boolean emptyCursorParameter
    );
}
