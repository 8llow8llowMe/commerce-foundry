package com.commercefoundry.domainlayer.paymentobservation.application.port.in;

import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentApprovalOutcomeResponse;
import java.time.Instant;

public interface PaymentApprovalOutcomeInternalUseCase {

    PaymentApprovalOutcomeResponse countApprovalOutcomes(Instant fromInclusive, Instant cutoffExclusive);
}
