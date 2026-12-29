package com.commercefoundry.domainlayer.member.adapter.in.web.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.SignupEmailCodeRequest;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.SignupEmailVerificationRequest;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SignupEmailVerificationResponse;
import com.commercefoundry.domainlayer.member.application.port.in.SignupEmailVerificationUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "회원가입 이메일 인증", description = "이메일 소유를 확인하고 일회용 가입 증표를 받는다")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/auth/sign-up")
public class SignupEmailVerificationWebController {

    private final SignupEmailVerificationUseCase useCase;

    @Operation(summary = "가입 인증 코드 발송 요청",
        description = "가입 여부나 발송 결과를 드러내지 않는 202 빈 봉투다. 재발송 대기 또는 한도 초과는 429 AUTH_041과 Retry-After(초)다.")
    @PreAuthorize("permitAll()")
    @PostMapping("/email-verification-requests")
    public ResponseEntity<Response<Void>> requestCode(@Valid @RequestBody SignupEmailCodeRequest request,
        @Parameter(hidden = true) @RequestHeader(name = "X-Client-Subject", required = false) String clientSubject) {
        useCase.requestCode(request.email(), clientSubject);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(Response.success());
    }

    @Operation(summary = "가입 인증 코드 확인",
        description = "정상 코드로 같은 이메일의 일회용 가입 증표를 받는다. 오입력·만료·재사용은 400 AUTH_079, 한도 초과는 429 AUTH_041과 Retry-After(초)다.")
    @PreAuthorize("permitAll()")
    @PostMapping("/email-verifications")
    public ResponseEntity<Response<SignupEmailVerificationResponse>> verify(@Valid @RequestBody SignupEmailVerificationRequest request,
        @Parameter(hidden = true) @RequestHeader(name = "X-Client-Subject", required = false) String clientSubject) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.verify(request.email(), request.code(), clientSubject)));
    }
}
