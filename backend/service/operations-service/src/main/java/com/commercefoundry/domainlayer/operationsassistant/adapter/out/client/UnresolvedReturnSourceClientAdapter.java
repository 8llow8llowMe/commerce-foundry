package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.UnresolvedReturnSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.UnresolvedReturnSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.UnresolvedReturnSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class UnresolvedReturnSourceClientAdapter implements UnresolvedReturnSourcePort {

    private final UnresolvedReturnSourceClient client;
    private final UnresolvedReturnSourceInternalResponseSupport responses;

    @Override
    public UnresolvedReturnCandidatePage readCandidates(Instant fromInclusive, Instant cutoffExclusive, int limit) {
        return responses.read(() -> client.readCandidates(fromInclusive.toString(), cutoffExclusive.toString(), limit), fromInclusive, cutoffExclusive, limit);
    }
}
