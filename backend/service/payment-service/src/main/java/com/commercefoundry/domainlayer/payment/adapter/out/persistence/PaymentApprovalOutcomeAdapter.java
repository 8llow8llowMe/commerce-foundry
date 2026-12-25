package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.custom.PaymentApprovalOutcomeCustomRepository;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentApprovalOutcomePort;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentApprovalOutcomeAdapter implements PaymentApprovalOutcomePort {

    private final PaymentApprovalOutcomeCustomRepository repository;

    @Override
    public List<PaymentApprovalOutcomes.CurrencyOutcome> countOutcomesByCurrency(Instant fromInclusive, Instant cutoffExclusive) {
        return repository.countOutcomesByCurrency(fromInclusive, cutoffExclusive);
    }
}
