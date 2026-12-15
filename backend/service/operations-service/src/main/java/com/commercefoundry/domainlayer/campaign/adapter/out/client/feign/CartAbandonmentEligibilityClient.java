package com.commercefoundry.domainlayer.campaign.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "cartAbandonmentEligibilityClient",
    configuration = InternalFeignClientConfiguration.class)
public interface CartAbandonmentEligibilityClient {
    @PostMapping("/internal/v1/carts/abandonment-eligibility")
    Response<EligibilityResponse> check(@RequestBody EligibilityRequest request);

    /** 큰 회원 ID 의 정밀도를 지키도록 십진 문자열로 보낸다. */
    record EligibilityRequest(String memberId, String expectedGeneration) {
    }

    record EligibilityResponse(Boolean eligible) {
    }
}
