package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.PaymentApprovalOutcomeSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.PaymentApprovalOutcomeSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.PaymentApprovalOutcomeSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentApprovalOutcomeSourceClientAdapter implements PaymentApprovalOutcomeSourcePort {

    private final PaymentApprovalOutcomeSourceClient client;
    private final PaymentApprovalOutcomeSourceInternalResponseSupport responses;

    @Override
    public PaymentApprovalOutcomes readOutcomes(Instant fromInclusive, Instant cutoffExclusive) {
        return responses.read(() -> client.readOutcomes(fromInclusive.toString(), cutoffExclusive.toString()), fromInclusive, cutoffExclusive);
    }
}
