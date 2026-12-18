package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * order 의 미처리 반품 검토 후보 (#224 P2, operations 전용 서비스 토큰). 본문은 계약 검증(중복 키 · 뒤따르는 토큰 거절)을 위해 원문 문자열로 받는다.
 * 타임아웃은 openfeign 기본 설정(연결 2초 · 읽기 3초)이다.
 */
@FeignClient(name = "${feign-client.target-services.order-service:order-service}", contextId = "unresolvedReturnSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface UnresolvedReturnSourceClient {

    @GetMapping("/internal/v1/claims/unresolved-return-review-candidates")
    ResponseEntity<String> readCandidates(
        @RequestParam("fromInclusive") String fromInclusive,
        @RequestParam("cutoffExclusive") String cutoffExclusive,
        @RequestParam("limit") int limit
    );
}
