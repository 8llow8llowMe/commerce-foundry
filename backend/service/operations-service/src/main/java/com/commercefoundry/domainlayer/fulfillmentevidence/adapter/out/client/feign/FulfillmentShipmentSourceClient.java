package com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "${feign-client.target-services.delivery-service:delivery-service}", contextId = "fulfillmentShipmentSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface FulfillmentShipmentSourceClient {

    @GetMapping("/internal/v1/shipment-observations")
    ResponseEntity<String> readShipments(@RequestParam("ids") String ids);
}
