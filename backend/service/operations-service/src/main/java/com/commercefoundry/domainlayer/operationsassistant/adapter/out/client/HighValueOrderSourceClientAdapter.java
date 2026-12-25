package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.HighValueOrderSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.HighValueOrderSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.HighValueOrderSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class HighValueOrderSourceClientAdapter implements HighValueOrderSourcePort {

    private final HighValueOrderSourceClient client;
    private final HighValueOrderSourceInternalResponseSupport responses;

    @Override
    public HighValueOrderCandidatePage readCandidates(
        Instant fromInclusive, Instant cutoffExclusive, long minKrwAmount, long minUsdAmount, long afterOrderId, int limit
    ) {
        return responses.read(
            () -> client.readCandidates(fromInclusive.toString(), cutoffExclusive.toString(), minKrwAmount, minUsdAmount, afterOrderId, limit),
            fromInclusive, cutoffExclusive, afterOrderId, limit);
    }
}
