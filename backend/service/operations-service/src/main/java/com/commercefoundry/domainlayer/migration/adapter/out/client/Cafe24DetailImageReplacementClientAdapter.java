package com.commercefoundry.domainlayer.migration.adapter.out.client;

import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageReplacementClient;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageReplacementInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class Cafe24DetailImageReplacementClientAdapter implements Cafe24DetailImageReplacementPort {

    private final Cafe24DetailImageReplacementClient client;
    private final Cafe24DetailImageReplacementInternalResponseSupport responseSupport;

    @Override
    public Replaced replace(long productId, long version, List<Approval> approvals) {
        return responseSupport.replace(client, productId, version, approvals);
    }
}
