package com.commercefoundry.domainlayer.member.adapter.in.web.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.MarketingConsentUpdateRequest;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.MemberProfileUpdateRequest;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.MarketingConsentResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.MemberProfileResponse;
import com.commercefoundry.domainlayer.member.application.port.in.MemberWebUseCase;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내 정보. 회원은 access 토큰의 memberId 로만 정한다 — 경로 · 본문으로 아이디를 받지 않는다 ({@code api-design-guide.md} §5).
 */
@Tag(name = "회원", description = "내 정보 조회 · 수정")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/members/me")
public class MemberWebController {

    private final MemberWebUseCase memberWebUseCase;

    @Operation(summary = "내 정보 조회", description = "토큰이 없으면 401(SECURITY_001), 토큰은 유효하지만 회원이 없으면 404(AUTH_003)다.")
    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public ResponseEntity<Response<MemberProfileResponse>> getMyProfile(@Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member) {
        return ResponseEntity.ok().body(Response.success(memberWebUseCase.getMyProfile(member.memberId())));
    }

    @Operation(
        summary = "내 정보 수정",
        description = "보낸 칸만 바꾸고 바뀐 내 정보를 돌려준다. 하나도 보내지 않으면 400(AUTH_115), 휴대폰 번호를 빈 문자열로 보내면 지운다. "
            + "마케팅 동의가 바뀌면 동의 이력을 한 줄 남긴다. 다른 요청이 먼저 고쳤으면 409(AUTH_004) — 다시 조회한 뒤 보낸다. 이메일 · 비밀번호는 여기서 바꾸지 않는다."
    )
    @PreAuthorize("isAuthenticated()")
    @PatchMapping
    public ResponseEntity<Response<MemberProfileResponse>> updateMyProfile(
        @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member, @Valid @RequestBody MemberProfileUpdateRequest request
    ) {
        return ResponseEntity.ok().body(Response.success(memberWebUseCase.updateMyProfile(member.memberId(), request.toCommand())));
    }

    @Operation(
        summary = "광고성 정보 수신 동의 저장",
        description = "화면의 두 체크 값(마케팅 수신 · 야간 수신)을 그대로 보낸다. 바뀐 항목만 동의 이력을 남기고 처리 결과(처리 시각)를 돌려준다 — 같은 값을 다시 보내면 "
            + "이력을 남기지 않고 changed=false 다. 야간(21:00~08:00) 수신은 마케팅 수신에 동의해야 선택할 수 있다(아니면 400 AUTH_163). "
            + "마케팅을 철회하면 야간 수신도 함께 철회된다. 값이 빠지면 400(AUTH_113 · AUTH_162), 회원이 없으면 404(AUTH_003), "
            + "다른 요청이 먼저 고쳤으면 409(AUTH_004)다."
    )
    @PreAuthorize("isAuthenticated()")
    @PutMapping("/marketing-consent")
    public ResponseEntity<Response<MarketingConsentResponse>> updateMyMarketingConsent(
        @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member, @Valid @RequestBody MarketingConsentUpdateRequest request
    ) {
        return ResponseEntity.ok().body(Response.success(memberWebUseCase.updateMyMarketingConsent(member.memberId(), request.toCommand())));
    }

    @Operation(
        summary = "광고성 정보 수신 동의 재확인",
        description = "재확인 주기가 지난 본인의 수신 동의를 계속 유지한다. 동의가 없거나 주기가 지나지 않았으면 이력 추가 없이 성공한다. "
            + "다른 요청이 먼저 회원 정보를 바꾸면 409(AUTH_004)다."
    )
    @PreAuthorize("hasRole('CUSTOMER')")
    @PostMapping("/marketing-consent/reconfirmations")
    public ResponseEntity<Response<Void>> reconfirmMyMarketingConsent(@Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member) {
        memberWebUseCase.reconfirmMyMarketingConsent(member.memberId());
        return ResponseEntity.ok(Response.success());
    }
}
