package com.commercefoundry.domainlayer.supportquality.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.JsonNode;

@FeignClient(
    name = "${feign-client.target-services.support-service:support-service}",
    contextId = "supportDailyQualityRebuildClient",
    configuration = InternalFeignClientConfiguration.class
)
public interface SupportDailyQualityRebuildClient {

    @PostMapping(path = "/internal/v1/support/metrics/daily-rebuilds", consumes = "application/json")
    ResponseEntity<JsonNode> rebuild(@RequestBody Request request);

    record Request(String metricDate, String asOf) {
    }
}
