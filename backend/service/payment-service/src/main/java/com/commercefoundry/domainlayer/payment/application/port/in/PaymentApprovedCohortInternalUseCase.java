package com.commercefoundry.domainlayer.payment.application.port.in;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.PaymentApprovedCohortResponse;
import java.time.Instant;
import java.util.List;

public interface PaymentApprovedCohortInternalUseCase {

    PaymentApprovedCohortResponse read(
        List<Instant> from, List<Instant> to, List<String> currencies,
        List<Instant> afterApprovedAt, List<Long> afterPaymentId
    );
}
