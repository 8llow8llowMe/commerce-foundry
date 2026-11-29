package com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.OrderSalesSummaryInternalResponse;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * order 결제 승인 코호트 매출 집계 (#220). 서킷 · 예외 변환은 {@code SalesReportSourceInternalResponseSupport}(서킷 {@code order-service}),
 * 읽기 타임아웃은 yml 의 이 contextId 설정이다.
 *
 * <p>{@code from} · {@code to} 는 {@code Instant#toString()}(ISO-8601 UTC, 예: {@code 2026-11-27T15:00:00Z})으로 넘긴다 — 받는 쪽
 * {@code @DateTimeFormat(iso = DATE_TIME)} 이 그 형식을 받고, 로케일 형식 문자열화를 거치지 않는다.
 */
@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "orderSalesSummaryClient",
    configuration = InternalFeignClientConfiguration.class)
public interface OrderSalesSummaryClient {

    @GetMapping("/internal/v1/orders/sales-summary")
    Response<OrderSalesSummaryInternalResponse> summarize(@RequestParam("from") String from, @RequestParam("to") String to);
}
