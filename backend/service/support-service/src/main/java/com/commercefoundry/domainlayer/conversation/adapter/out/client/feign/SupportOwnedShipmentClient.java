package com.commercefoundry.domainlayer.conversation.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "${feign-client.target-services.delivery-service:delivery-service}", contextId = "supportOwnedShipmentClient",
    configuration = InternalFeignClientConfiguration.class)
public interface SupportOwnedShipmentClient {

    @GetMapping("/internal/v1/shipments/{orderId}/support-status")
    Response<StatusResponse> find(@PathVariable("orderId") long orderId, @RequestParam("memberId") long memberId);

    record StatusResponse(String status) {
    }
}
