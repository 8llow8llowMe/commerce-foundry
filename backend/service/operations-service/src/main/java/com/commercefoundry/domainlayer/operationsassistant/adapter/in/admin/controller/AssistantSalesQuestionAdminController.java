package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request.AssistantSalesQuestionSubmitRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionSubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantSalesQuestionAdminUseCase;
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

@Tag(name = "[어드민] 운영 비서")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(AssistantSalesQuestionAdminController.PATH)
public class AssistantSalesQuestionAdminController {

    static final String PATH = "/api/v1/admin/assistant/questions";

    private final AssistantSalesQuestionAdminUseCase useCase;

    @Operation(summary = "순매출 질문 접수",
        description = "정해진 집계 입력(기간 단위 · 날짜 · 통화 · 근거 리포트 작업)으로 질문을 접수하고 202와 조회 경로(Location)를 반환합니다. "
            + "같은 Idempotency-Key와 같은 입력으로 진행 중인 질문이 있으면 그 질문을 replayed=true로 돌려주고, 입력이 다르면 409입니다. "
            + "접수가 꺼져 있거나 처리기가 준비되지 않았으면 503입니다.")
    @PreAuthorize(AdminAuthority.REPORT_READ)
    @AdminAudited(action = "ASSISTANT_QUESTION_SUBMIT")
    @PostMapping
    public ResponseEntity<Response<AssistantSalesQuestionSubmitResponse>> submit(
        @AuthenticationPrincipal MemberPrincipal principal,
        // 필수지만 required=false 로 받는다 — 누락 · 형식 오류(400)보다 권한 확인(403)이 먼저 오도록 Facade 가 검증한다
        @Parameter(description = "같은 질문을 다시 보낼 때 쓰는 UUID (필수, 대소문자 무관)", required = true, example = "11f0a000-0000-4000-8000-000000000001")
        @RequestHeader(value = "Idempotency-Key", required = false) String requestKey,
        @RequestBody(required = false) AssistantSalesQuestionSubmitRequest request
    ) {
        var response = useCase.submit(principal, AssistantSalesQuestionSubmitRequest.toCommand(requestKey, request));
        return ResponseEntity.accepted().location(URI.create(PATH + "/" + response.questionId()))
            .cacheControl(CacheControl.noStore()).body(Response.success(response));
    }

    @Operation(summary = "본인 순매출 질문 조회", description = "저장된 질문과 원천 작업 상태 및 확인된 순매출 근거를 반환합니다.")
    @PreAuthorize(AdminAuthority.REPORT_READ)
    @GetMapping("/{questionId}")
    public ResponseEntity<Response<AssistantSalesQuestionResponse>> get(
        @AuthenticationPrincipal MemberPrincipal principal,
        @Parameter(description = "저장된 질문 작업 아이디", example = "9250000000000001")
        @PathVariable String questionId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.get(principal, questionId)));
    }
}
