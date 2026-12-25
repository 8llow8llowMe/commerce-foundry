package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * order 의 고액 주문 검토 후보 (#224, operations 전용 서비스 토큰). 본문은 계약 검증(중복 키 · 뒤따르는 토큰 거절)을 위해 원문 문자열로 받는다.
 * 타임아웃은 연결 2초 · 읽기 7초다(application.yml highValueOrderSourceClient — 서버 읽기 트랜잭션 5초 상한이 먼저 걸리게). 시각 인자는 ISO-8601 Instant 문자열이다(원천은 {@code @DateTimeFormat(iso = DATE_TIME)} 로 받는다).
 */
@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "highValueOrderSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface HighValueOrderSourceClient {

    @GetMapping("/internal/v1/orders/high-value-review-candidates")
    ResponseEntity<String> readCandidates(
        @RequestParam("fromInclusive") String fromInclusive,
        @RequestParam("cutoffExclusive") String cutoffExclusive,
        @RequestParam("minKrwAmount") long minKrwAmount,
        @RequestParam("minUsdAmount") long minUsdAmount,
        @RequestParam("afterOrderId") long afterOrderId,
        @RequestParam("limit") int limit
    );
}
