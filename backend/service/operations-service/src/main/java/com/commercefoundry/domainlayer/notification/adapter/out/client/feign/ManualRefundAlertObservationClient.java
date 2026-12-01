package com.commercefoundry.domainlayer.notification.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import tools.jackson.databind.JsonNode;

@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "manualRefundAlertObservationClient",
    configuration = InternalFeignClientConfiguration.class)
public interface ManualRefundAlertObservationClient {

    @GetMapping("/internal/v1/manual-refund-reconciliations/observation")
    ResponseEntity<JsonNode> observation();
}
