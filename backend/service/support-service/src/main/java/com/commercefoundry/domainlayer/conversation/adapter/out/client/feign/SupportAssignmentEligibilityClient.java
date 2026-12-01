package com.commercefoundry.domainlayer.conversation.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import tools.jackson.databind.JsonNode;

@FeignClient(
    name = "${feign-client.target-services.auth-service:auth-service}",
    contextId = "supportAssignmentEligibilityClient",
    configuration = InternalFeignClientConfiguration.class)
public interface SupportAssignmentEligibilityClient {

    @GetMapping("/internal/v1/support-assignment-eligibility/{memberId}")
    Response<JsonNode> lookup(@PathVariable("memberId") long memberId);
}
