package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.RepeatedCancellationSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.RepeatedCancellationSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.RepeatedCancellationSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMemberPage;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RepeatedCancellationSourceClientAdapter implements RepeatedCancellationSourcePort {

    private final RepeatedCancellationSourceClient client;
    private final RepeatedCancellationSourceInternalResponseSupport responses;

    @Override
    public RepeatedCancellationMemberPage readMembers(Instant fromInclusive, Instant cutoffExclusive, int minOrders, long afterMemberId, int limit) {
        return responses.read(() -> client.readMembers(fromInclusive.toString(), cutoffExclusive.toString(), minOrders, afterMemberId, limit),
            fromInclusive, cutoffExclusive, minOrders, afterMemberId, limit);
    }
}
