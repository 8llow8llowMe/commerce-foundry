package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "${feign-client.target-services.payment-service:payment-service}", contextId = "contributionMarginPaymentApprovalSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface ContributionMarginPaymentApprovalSourceClient {

    @GetMapping("/internal/v1/payments/approved-cohort")
    ResponseEntity<String> findApprovals(
        @RequestParam("from") String from, @RequestParam("to") String to,
        @RequestParam(value = "currency", required = false) String currency,
        @RequestParam(value = "afterApprovedAt", required = false) String afterApprovedAt,
        @RequestParam(value = "afterPaymentId", required = false) String afterPaymentId
    );
}
