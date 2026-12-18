package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.PaymentUnknownSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.PaymentUnknownSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.PaymentUnknownSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentUnknownSourceClientAdapter implements PaymentUnknownSourcePort {

    private final PaymentUnknownSourceClient client;
    private final PaymentUnknownSourceInternalResponseSupport responses;

    @Override
    public PaymentUnknownCandidatePage readCandidates(Instant fromInclusive, Instant cutoffExclusive, int limit) {
        return responses.read(() -> client.readCandidates(fromInclusive.toString(), cutoffExclusive.toString(), limit), fromInclusive, cutoffExclusive, limit);
    }
}
