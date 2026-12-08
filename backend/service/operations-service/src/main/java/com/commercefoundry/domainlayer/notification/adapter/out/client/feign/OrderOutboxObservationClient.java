package com.commercefoundry.domainlayer.notification.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import tools.jackson.databind.JsonNode;

@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "orderOutboxObservationClient",
    configuration = InternalFeignClientConfiguration.class)
public interface OrderOutboxObservationClient {

    @GetMapping("/internal/v1/outbox-observations/ready")
    ResponseEntity<JsonNode> ready();
}
