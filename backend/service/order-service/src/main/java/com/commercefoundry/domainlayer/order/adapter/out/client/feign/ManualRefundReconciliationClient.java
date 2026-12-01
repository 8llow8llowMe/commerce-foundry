package com.commercefoundry.domainlayer.order.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import tools.jackson.databind.JsonNode;

@FeignClient(
    name = "${feign-client.target-services.payment-service:payment-service}",
    contextId = "manualRefundReconciliationClient",
    configuration = InternalFeignClientConfiguration.class)
public interface ManualRefundReconciliationClient {

    @GetMapping("/internal/v1/manual-refund-reconciliations/candidates")
    JsonNode candidates(
        @RequestParam("afterClaimId") long afterClaimId,
        @RequestParam(value = "upperClaimId", required = false) Long upperClaimId,
        @RequestParam("size") int size
    );
}
