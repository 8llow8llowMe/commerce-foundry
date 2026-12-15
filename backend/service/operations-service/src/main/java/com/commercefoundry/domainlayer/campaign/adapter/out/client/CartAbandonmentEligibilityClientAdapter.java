package com.commercefoundry.domainlayer.campaign.adapter.out.client;

import com.commercefoundry.domainlayer.campaign.adapter.out.client.feign.CartAbandonmentEligibilityClient;
import com.commercefoundry.domainlayer.campaign.adapter.out.client.support.CartAbandonmentEligibilityInternalResponseSupport;
import com.commercefoundry.domainlayer.campaign.application.port.out.CartAbandonmentEligibilityQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CartAbandonmentEligibilityClientAdapter implements CartAbandonmentEligibilityQueryPort {
    private final CartAbandonmentEligibilityClient client;
    private final CartAbandonmentEligibilityInternalResponseSupport responseSupport;

    @Override
    public boolean isActive(long memberId, String expectedGeneration) {
        return responseSupport.call(client, memberId, expectedGeneration);
    }
}
