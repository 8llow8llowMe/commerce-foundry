package com.commercefoundry.domainlayer.member.adapter.in.web.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.CustomerPasswordResetLinkRequest;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.CustomerPasswordResetRequest;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.CustomerPasswordResetResponse;
import com.commercefoundry.domainlayer.member.application.port.in.CustomerPasswordResetWebUseCase;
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

@Tag(name = "고객 비밀번호 재설정", description = "이메일로 받은 일회용 링크로 비밀번호를 다시 정한다")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/auth")
public class CustomerPasswordResetWebController {

    private final CustomerPasswordResetWebUseCase customerPasswordResetWebUseCase;

    @Operation(
        summary = "비밀번호 재설정 링크 요청",
        description = "가입한 고객이면 재설정 링크를 메일로 보낸다. 간편 로그인으로 처음 가입한 계정에는 링크 대신 간편 로그인 안내 메일을 보낸다. 가입 여부 · 계정 종류 · 발송 결과와 관계없이 같은 200 빈 봉투다 — 메일이 갔다고 단정하는 문구를 쓰지 않는다. "
            + "요청이 많으면 429(AUTH_067) + Retry-After(초)이고 이것도 가입 여부와 무관하다. 기능이 꺼져 있으면 503(AUTH_068), "
            + "시도 계수 저장소 장애는 503(AUTH_013)이다. 로그인 없이 호출한다."
    )
    @PreAuthorize("permitAll()")
    @PostMapping("/password-reset-requests")
    public ResponseEntity<Response<Void>> requestLink(
        @Valid @RequestBody CustomerPasswordResetLinkRequest request,
        @Parameter(hidden = true) @RequestHeader(name = "X-Client-Subject", required = false) String clientSubject
    ) {
        customerPasswordResetWebUseCase.requestLink(request.email(), clientSubject);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success());
    }

    @Operation(
        summary = "비밀번호 재설정",
        description = "메일 링크의 토큰으로 비밀번호를 바꾸고 이 고객의 카카오 · 네이버 연결과 refresh 토큰을 모두 없앤다. 새 토큰은 주지 않는다 — 다시 로그인한다. "
            + "해제한 연결이 있었으면 socialAccountsUnlinked 가 true 다. 만료 · 위조 · 재사용 · 운영자용 토큰은 같은 400(AUTH_066)이다. "
            + "다른 계정 변경과 겹치면 409(AUTH_069)이고 링크는 이미 소진돼 새 링크가 필요하다. "
            + "시도가 많으면 429(AUTH_067) + Retry-After(초), 기능이 꺼져 있으면 503(AUTH_068), 세션을 폐기하지 못하면 503(AUTH_013)이고 비밀번호와 연결은 바뀌지 않는다. "
            + "로그인 없이 호출한다."
    )
    @PreAuthorize("permitAll()")
    @PostMapping("/password-reset")
    public ResponseEntity<Response<CustomerPasswordResetResponse>> reset(
        @Valid @RequestBody CustomerPasswordResetRequest request,
        @Parameter(hidden = true) @RequestHeader(name = "X-Client-Subject", required = false) String clientSubject
    ) {
        CustomerPasswordResetResponse response = customerPasswordResetWebUseCase.reset(request.token(), request.newPassword(), clientSubject);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(response));
    }
}
