package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.request.WithdrawalRequest;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalResponse;
import com.commercefoundry.domainlayer.withdrawal.application.port.in.WithdrawalWebUseCase;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원 탈퇴 (#884). 회원은 access 토큰의 memberId 로만 정한다 — 경로 · 본문으로 아이디를 받지 않는다 ({@code api-design-guide.md} §5).
 */
@Tag(name = "회원 탈퇴", description = "탈퇴 가능 여부 미리보기와 탈퇴")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
public class WithdrawalWebController {

    private final WithdrawalWebUseCase withdrawalWebUseCase;

    @Operation(
        summary = "탈퇴 가능 여부 미리보기",
        description = "지금 탈퇴할 수 있는지와 막는 사유(진행 중 주문 · 구매확정 대기 주문 · 진행 중 취소 · 반품 · 환불 실패)를 건수로 돌려준다. "
            + "탈퇴 기능이 켜져 있는지(enabled)와 연결된 간편 로그인 제공자도 함께 준다. 꺼져 있어도 탈퇴 가능 여부와 막는 사유는 똑같이 답한다. 아무것도 바꾸지 않으며 응답은 캐시하지 않는다(Cache-Control: no-store). "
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

    @Operation(
        summary = "회원 탈퇴",
        description = "본인을 다시 확인하고, 막는 사유가 없으면 탈퇴시킨다. 되돌릴 수 없다. 비밀번호를 쓰는 계정은 currentPassword, "
            + "간편 로그인 전용 계정은 refreshToken(최근 10분 안에 로그인한 것)을 보낸다. 이메일 · 이름 · 전화 · 배송지 · 간편 로그인 연결을 지우고 모든 기기의 로그인을 끊는다. "
            + "200 이면 BFF 가 access · refresh 쿠키를 지운다 — 새 토큰은 주지 않는다. "
            + "응답을 못 받고 다시 보내 401(게이트웨이 SECURITY_004 · AUTH_011)이나 404 AUTH_003 이면, 또는 500(AUTH_075)이면 이미 탈퇴했을 수 있다. "
            + "기능이 꺼져 있으면 503(AUTH_071)이고 아무것도 바꾸지 않는다. 막는 사유가 있으면 409(AUTH_072) — 사유는 미리보기를 다시 불러 보여 준다. "
            + "본인 확인 실패는 400(비밀번호 AUTH_058, 최근 로그인 AUTH_073), 비밀번호 확인 횟수 초과는 429(AUTH_059), 시도 제한이 꺼진 환경은 503(AUTH_060), 다른 계정 변경과 겹치면 409(AUTH_074 · AUTH_004), "
            + "주문 정보를 확인하지 못하면 503(AUTH_065), 로그인 저장소 장애는 503(AUTH_013)이다. 고객 토큰만 부를 수 있다(운영자 403 SECURITY_005)."
    )
    @PreAuthorize("hasRole('CUSTOMER')")
    @PostMapping("/api/v1/members/me/withdrawal")
    public ResponseEntity<Response<WithdrawalResponse>> withdraw(
        @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member, @Valid @RequestBody(required = false) WithdrawalRequest request
    ) {
        WithdrawalResponse response = withdrawalWebUseCase.withdraw(member.memberId(), member.issuedAt(), member.tokenId(),
            request == null ? null : request.currentPassword(), request == null ? null : request.refreshToken());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(response));
    }
}
