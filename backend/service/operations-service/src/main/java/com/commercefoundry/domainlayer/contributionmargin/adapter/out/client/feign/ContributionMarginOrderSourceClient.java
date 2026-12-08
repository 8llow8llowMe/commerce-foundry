package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "contributionMarginOrderSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface ContributionMarginOrderSourceClient {

    @GetMapping("/internal/v1/orders/sales-lines")
    ResponseEntity<String> findOrders(
        @RequestParam("from") String from, @RequestParam("to") String to, @RequestParam(value = "currency", required = false) String currency,
        @RequestParam("size") int size, @RequestParam(value = "afterApprovedAt", required = false) String afterApprovedAt,
        @RequestParam(value = "afterApprovalId", required = false) String afterApprovalId
    );
}
