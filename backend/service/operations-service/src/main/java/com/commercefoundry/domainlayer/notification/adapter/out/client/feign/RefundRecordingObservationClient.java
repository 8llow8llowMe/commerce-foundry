package com.commercefoundry.domainlayer.notification.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import tools.jackson.databind.JsonNode;

/** order-service 환불 기록 연속 실패 관측 (#727, {@code api-design-guide.md} §1-5b). 본문은 support 가 검증한다. */
@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "refundRecordingObservationClient",
    configuration = InternalFeignClientConfiguration.class)
public interface RefundRecordingObservationClient {

    @GetMapping("/internal/v1/claim-refund-recordings/observation")
    JsonNode observation();
}
