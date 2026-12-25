package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.SharedShippingAddressSourceClient;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support.SharedShippingAddressSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.SharedShippingAddressSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroupPage;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SharedShippingAddressSourceClientAdapter implements SharedShippingAddressSourcePort {

    private final SharedShippingAddressSourceClient client;
    private final SharedShippingAddressSourceInternalResponseSupport responses;

    @Override
    public SharedShippingAddressGroupPage readGroups(Instant fromInclusive, Instant cutoffExclusive, int minMembers, long afterOrderId, int limit) {
        return responses.read(() -> client.readGroups(fromInclusive.toString(), cutoffExclusive.toString(), minMembers, afterOrderId, limit),
            fromInclusive, cutoffExclusive, minMembers, afterOrderId, limit);
    }
}
