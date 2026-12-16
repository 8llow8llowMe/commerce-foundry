package com.commercefoundry.domainlayer.withdrawal.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.withdrawal.adapter.out.client.feign.dto.MemberOrderObservationInternalResponse;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * order-service internal 회원 범위 주문 · 클레임 상태 관측 (#884 BE-2 · BE-3a). 서비스 토큰을 싣는다({@link InternalFeignClientConfiguration}) —
 * 사용자 {@code Authorization} 은 넘기지 않는다 ({@code security-guide.md} §9-5). {@code name} 은 대상의 Eureka 서비스 ID 이자 서비스 토큰의 {@code aud} 다.
 * order-service 는 이 엔드포인트의 허용 호출자로 {@code SERVICE_auth-service} 하나만 선언한다.
 *
 * <p>직접 부르지 않는다 — 서킷 · 예외 변환 · 계약 검사는 {@code MemberOrderObservationInternalResponseSupport} 가 하고, application 에는
 * {@code MemberOrderObservationPort} 로만 나간다. 타임아웃은 {@code spring.cloud.openfeign.client.config.memberOrderObservationClient}(연결 1초 · 응답 3초)다.
 */
@FeignClient(
    name = "${feign-client.target-services.order-service:order-service}",
    contextId = "memberOrderObservationClient",
    configuration = InternalFeignClientConfiguration.class)
public interface MemberOrderObservationClient {

    /** 주문이 없는 회원과 없는 회원은 같은 응답(전 상태 0 건)이다. 조회 실패는 503 {@code ORDER_071} 이다. */
    @GetMapping("/internal/v1/members/{memberId}/order-observation")
    Response<MemberOrderObservationInternalResponse> getOrderObservation(@PathVariable("memberId") long memberId);
}
