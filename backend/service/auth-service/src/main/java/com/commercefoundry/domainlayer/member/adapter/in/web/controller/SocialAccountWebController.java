package com.commercefoundry.domainlayer.member.adapter.in.web.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.*;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.*;
import com.commercefoundry.domainlayer.member.application.port.in.SocialAccountWebUseCase;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Tag(name = "소셜 계정 연결", description = "일반 계정의 카카오 · 네이버 연결과 해제")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/members/me/social-accounts")
public class SocialAccountWebController {
    private final SocialAccountWebUseCase useCase;

    @Operation(summary = "연결된 소셜 제공자 조회", description = "passwordEnabled 가 false 면 간편 로그인으로 처음 가입한 계정이라 연결 · 해제할 수 없다. 화면은 이 값으로 버튼을 가린다.")
    @GetMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<Response<SocialAccountsResponse>> list(@Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.list(member.memberId())));
    }

    @Operation(summary = "비밀번호 재인증 후 연결 인가 URL 발급", description = "로그인용과 별도 목적의 state · verifier를 같은 탭에 보관한다. 비밀번호 재설정이나 연결 해제 전에 받은 access 토큰은 401 AUTH_011 이다. "
        + "간편 로그인 전용 계정은 비밀번호를 비교하기 전에 409 AUTH_070 이다.")
    @PostMapping("/{provider}/authorize-url")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<Response<SocialAuthorizationResponse>> authorize(
        @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "kakao 또는 naver", required = true) @PathVariable String provider,
        @Valid @RequestBody SocialAccountAuthorizationRequest request
    ) {
        var response = useCase.authorize(member.memberId(), member.issuedAt(), provider, request.currentPassword());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(response));
    }

    @Operation(summary = "기존 계정에 소셜 식별자 연결", description = "이미 같은 계정에 연결됐으면 성공한다. 토큰을 발급하지 않는다. 비밀번호 재설정이나 연결 해제 전에 받은 access 토큰은 401 AUTH_011 이다. "
        + "간편 로그인 전용 계정은 409 AUTH_070 이다.")
    @PostMapping("/{provider}")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<Response<SocialAccountsResponse>> link(
        @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "kakao 또는 naver", required = true) @PathVariable String provider,
        @Valid @RequestBody SocialAccountLinkRequest request
    ) {
        var response = useCase.link(member.memberId(), member.issuedAt(), provider, request.code(), request.state(), request.verifier());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(response));
    }

    @Operation(summary = "비밀번호 재인증 후 소셜 연결 해제", description = "연결을 지우면 sessionsRevoked 가 true 이고 현재 기기를 포함한 모든 로그인이 끊긴다. 새 토큰은 주지 않으므로 화면은 로그아웃하고 "
        + "로그인으로 보낸다. 연결돼 있지 않던 제공자는 false 이고 로그인을 그대로 둔다. 응답을 못 받고 다시 보내 401 AUTH_011 이면 첫 요청이 이미 끝났을 수 있으니 로그인한 뒤 목록으로 확인한다. "
        + "소셜 로그인 기능이 꺼져 있어도 해제된다. 간편 로그인 전용 계정은 비밀번호를 비교하기 전에 409 AUTH_070 이다.")
    @PostMapping("/{provider}/disconnection")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<Response<SocialAccountDisconnectionResponse>> disconnect(
        @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "kakao 또는 naver", required = true) @PathVariable String provider,
        @Valid @RequestBody SocialAccountDisconnectionRequest request
    ) {
        var response = useCase.disconnect(member.memberId(), member.issuedAt(), provider, request.currentPassword());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(response));
    }
}
