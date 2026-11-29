package com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.PaymentApprovalSummaryInternalResponse;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * payment 정상 승인 집계 (#550). 서킷 {@code payment-service}. {@code from} · {@code to} 는 {@code Instant#toString()} 이다({@link OrderSalesSummaryClient} 와 같다).
 */
@FeignClient(name = "${feign-client.target-services.payment-service:payment-service}", contextId = "paymentApprovalSummaryClient",
    configuration = InternalFeignClientConfiguration.class)
public interface PaymentApprovalSummaryClient {

    @GetMapping("/internal/v1/payments/approval-summary")
    Response<PaymentApprovalSummaryInternalResponse> summarize(@RequestParam("from") String from, @RequestParam("to") String to);
}
