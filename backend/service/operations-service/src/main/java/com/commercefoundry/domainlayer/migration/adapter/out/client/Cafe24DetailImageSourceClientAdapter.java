package com.commercefoundry.domainlayer.migration.adapter.out.client;

import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageSourceClient;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class Cafe24DetailImageSourceClientAdapter implements Cafe24DetailImageSourceQueryPort {

    private final Cafe24DetailImageSourceClient client;
    private final Cafe24DetailImageSourceInternalResponseSupport responseSupport;

    @Override
    public Sources findSources(long productId) {
        return responseSupport.fetch(client, productId);
    }
}
