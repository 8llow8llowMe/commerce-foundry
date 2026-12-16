package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.application.port.in.WithdrawalWebUseCase;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원 탈퇴 (#884). 회원은 access 토큰의 memberId 로만 정한다 — 경로 · 본문으로 아이디를 받지 않는다 ({@code api-design-guide.md} §5).
 * 탈퇴 실행은 BE-3b 다.
 */
@Tag(name = "회원 탈퇴", description = "탈퇴 가능 여부 미리보기")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
public class WithdrawalWebController {

    private final WithdrawalWebUseCase withdrawalWebUseCase;

    @Operation(
        summary = "탈퇴 가능 여부 미리보기",
        description = "지금 탈퇴할 수 있는지와 막는 사유(진행 중 주문 · 구매확정 대기 주문 · 진행 중 취소 · 반품 · 환불 실패)를 건수로 돌려준다. "
            + "연결된 간편 로그인 제공자도 함께 준다. 아무것도 바꾸지 않으며 응답은 캐시하지 않는다(Cache-Control: no-store). "
            + "고객 토큰만 부를 수 있다(운영자 403 SECURITY_005). 회원이 없거나 탈퇴했으면 404(AUTH_003), "
            + "주문 정보를 확인하지 못하면 503(AUTH_065) — 이때는 탈퇴 가능으로 보지 않는다."
    )
    @PreAuthorize("hasRole('CUSTOMER')")
    @GetMapping("/api/v1/members/me/withdrawal")
    public ResponseEntity<Response<WithdrawalPreviewResponse>> getMyWithdrawalPreview(
        @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(withdrawalWebUseCase.getMyWithdrawalPreview(member.memberId())));
    }
}
