package com.commercefoundry.domainlayer.notification.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import tools.jackson.databind.JsonNode;

/** order-service 결제 반영 재고 복원 작업 관측 (#808, {@code api-design-guide.md} §1-5a). 본문은 support 가 검증한다. */
@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "paymentRestorationObservationClient",
    configuration = InternalFeignClientConfiguration.class)
public interface PaymentRestorationObservationClient {
    @GetMapping("/internal/v1/payment-restorations/observation")
    JsonNode observation();
}
