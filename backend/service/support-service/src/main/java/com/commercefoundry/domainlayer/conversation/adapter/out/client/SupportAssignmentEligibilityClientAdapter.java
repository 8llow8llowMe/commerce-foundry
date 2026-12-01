package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.support.SupportAssignmentEligibilityInternalResponseSupport;
import com.commercefoundry.domainlayer.conversation.application.port.out.SupportAssignmentEligibilityPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SupportAssignmentEligibilityClientAdapter implements SupportAssignmentEligibilityPort {

    private final SupportAssignmentEligibilityClient client;
    private final SupportAssignmentEligibilityInternalResponseSupport responses;

    @Override
    public boolean isEligible(long memberId) {
        return responses.lookup(() -> client.lookup(memberId));
    }
}
