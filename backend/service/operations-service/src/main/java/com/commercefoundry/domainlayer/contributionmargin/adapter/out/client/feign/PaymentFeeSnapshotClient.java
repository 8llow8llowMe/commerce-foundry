package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import tools.jackson.databind.JsonNode;

@FeignClient(name = "${feign-client.target-services.payment-service:payment-service}", contextId = "contributionMarginPaymentFeeClient",
    configuration = InternalFeignClientConfiguration.class)
public interface PaymentFeeSnapshotClient {

    @GetMapping("/internal/v1/settlements/payment-fees")
    Response<Snapshot> getFees(@RequestParam("ids") List<Long> ids);

    record Snapshot(Boolean settlementEnabled, List<Item> items) {
    }

    record Item(String paymentId, Code feeStatus, Amount feeAmount) {
    }

    record Code(String code) {
    }

    /** 누락된 amount와 확정 0을 구분한다. */
    record Amount(JsonNode amount, String currency) {
    }
}
