package com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "fulfillmentOrderSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface FulfillmentOrderSourceClient {

    @GetMapping("/internal/v1/orders/overdue-fulfillment-candidates")
    ResponseEntity<String> readCandidates(
        @RequestParam("fromInclusive") String fromInclusive,
        @RequestParam("cutoffExclusive") String cutoffExclusive,
        @RequestParam("limit") int limit
    );
}
