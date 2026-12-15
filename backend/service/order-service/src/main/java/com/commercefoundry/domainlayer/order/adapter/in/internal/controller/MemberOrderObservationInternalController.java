package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.MemberOrderObservationInternalResponse;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.application.port.in.MemberOrderObservationInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원 범위 주문 · 클레임 상태 관측 (#884 BE-2, {@code member-withdrawal-evidence.md}). 호출자는 auth-service 하나다 — 인증된 고객의 저장 회원 상태를 확인한 뒤
 * 양수 회원 아이디를 넘긴다(연결은 BE-3a). 사실만 돌려주고 탈퇴 허가 · 거절을 판정하지 않으며 캐시하지 않는다.
 *
 * <p>서비스 토큰이 없거나 틀린 요청은 internal 보안 체인이 이 컨트롤러에 닿기 전에 401({@code SECURITY_007})로 막는다.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/members")
public class MemberOrderObservationInternalController {

    private final MemberOrderObservationInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_auth-service')")
    @GetMapping("/{memberId}/order-observation")
    public ResponseEntity<Response<MemberOrderObservationInternalResponse>> observe(
        @PathVariable @Positive(message = OrderValidationMessage.MEMBER_ID_POSITIVE) long memberId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.observe(memberId)));
    }
}
