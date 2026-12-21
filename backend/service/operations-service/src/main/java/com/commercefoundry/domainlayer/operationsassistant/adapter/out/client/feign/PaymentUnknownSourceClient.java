package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * payment 의 결과 미확정(UNKNOWN) 결제 후보 (#224 P3-1 PR-C, operations 전용 서비스 토큰). 본문은 계약 검증(중복 키 · 뒤따르는 토큰 거절)을 위해 원문 문자열로 받는다.
 * 타임아웃은 openfeign 기본 설정(연결 2초 · 읽기 3초)이다. 시각 인자는 ISO-8601 Instant 문자열이다(원천은 {@code @DateTimeFormat(iso = DATE_TIME)} 로 받는다).
 */
@FeignClient(name = "${feign-client.target-services.payment-service:payment-service}", contextId = "paymentUnknownSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface PaymentUnknownSourceClient {

    @GetMapping("/internal/v1/payment-observations/unknown-candidates")
    ResponseEntity<String> readCandidates(
        @RequestParam("fromInclusive") String fromInclusive,
        @RequestParam("cutoffExclusive") String cutoffExclusive,
        @RequestParam("limit") int limit,
        @RequestParam(value = "afterApprovalStartedAt", required = false) String afterApprovalStartedAt,
        @RequestParam(value = "afterPaymentId", required = false) String afterPaymentId
    );
}
