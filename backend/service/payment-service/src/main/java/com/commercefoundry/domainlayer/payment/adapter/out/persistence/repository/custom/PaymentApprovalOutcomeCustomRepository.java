package com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.custom;

import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes;
import java.time.Instant;
import java.util.List;

public interface PaymentApprovalOutcomeCustomRepository {
    List<PaymentApprovalOutcomes.CurrencyOutcome> countOutcomesByCurrency(Instant fromInclusive, Instant cutoffExclusive);
}
