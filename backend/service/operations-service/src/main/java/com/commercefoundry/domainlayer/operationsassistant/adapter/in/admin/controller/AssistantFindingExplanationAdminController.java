package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request.AssistantFindingExplanationSubmitRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationSubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingExplanationAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 어드민 운영 비서 탐지 결과 설명 (#224, {@code operations-assistant.md} "탐지 결과 설명").
 *
 * <p>URL 단계는 탐지 결과 목록의 권한에 {@code REPORT_READ} 를 더한다 — 작업 결과 조회와 실행 시 권한 재확인이 {@code REPORT_READ} 기준이라서다.
 * 어떤 종류를 설명할지는 유스케이스가 목록과 같은 판정으로 다시 거른다.
 */
@Tag(name = "[어드민] 운영 비서")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(AssistantFindingExplanationAdminController.PATH)
public class AssistantFindingExplanationAdminController {

    static final String PATH = "/api/v1/admin/assistant/finding-explanations";
    static final String AUTHORITY = AdminAuthority.REPORT_READ + " and " + AssistantFindingAdminController.READ_AUTHORITY;

    private final AssistantFindingExplanationAdminUseCase useCase;

    @Operation(summary = "탐지 결과 설명 접수",
        description = "한 탐지 종류의 확인이 필요한 결과를 설명하는 작업을 접수하고 202와 조회 경로(Location)를 반환합니다. 건수 · 기준 문장은 서버가 만들고 AI는 함께 보여 줄 문장만 고릅니다. "
            + "탐지 결과 목록에 보이지 않는 종류(모르는 종류 · 권한 밖 · 꺼진 탐지)는 404입니다. "
            + "같은 Idempotency-Key와 같은 종류로 진행 중인 설명이 있으면 그 설명을 replayed=true로 돌려주고, 종류가 다르면 409입니다. "
            + "접수가 꺼져 있거나 AI가 준비되지 않았으면 503이고, 탐지 결과 목록은 그대로 볼 수 있습니다.")
    @PreAuthorize(AUTHORITY)
    @AdminAudited(action = "ASSISTANT_FINDING_EXPLANATION_REQUEST")
    @PostMapping
    public ResponseEntity<Response<AssistantFindingExplanationSubmitResponse>> submit(
        @AuthenticationPrincipal MemberPrincipal principal,
        // 필수지만 required=false 로 받는다 — 누락 · 형식 오류(400)보다 권한 확인(403)이 먼저 오도록 Facade 가 검증한다
        @Parameter(description = "같은 요청을 다시 보낼 때 쓰는 UUID (필수, 대소문자 무관)", required = true, example = "11f0a000-0000-4000-8000-000000000001")
        @RequestHeader(value = "Idempotency-Key", required = false) String requestKey,
        @RequestBody(required = false) AssistantFindingExplanationSubmitRequest request
    ) {
        var response = useCase.submit(principal, AssistantFindingExplanationSubmitRequest.toCommand(requestKey, request));
        return ResponseEntity.accepted().location(URI.create(PATH + "/" + response.explanationId()))
            .cacheControl(CacheControl.noStore()).body(Response.success(response));
    }

    @Operation(summary = "본인 탐지 결과 설명 조회",
        description = "본인이 접수한 설명의 상태와 내용을 반환합니다. 지금 그 탐지 종류를 볼 수 없으면(권한이 바뀌었거나 탐지가 꺼짐) 404입니다. "
            + "확인이 필요한 결과가 없어도 완료(SUCCEEDED)이며 openCount가 0입니다.")
    @PreAuthorize(AUTHORITY)
    @GetMapping("/{explanationId}")
    public ResponseEntity<Response<AssistantFindingExplanationResponse>> get(
        @AuthenticationPrincipal MemberPrincipal principal,
        @Parameter(description = "설명 아이디", example = "9250000000000001")
        @PathVariable String explanationId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.get(principal, explanationId)));
    }
}
