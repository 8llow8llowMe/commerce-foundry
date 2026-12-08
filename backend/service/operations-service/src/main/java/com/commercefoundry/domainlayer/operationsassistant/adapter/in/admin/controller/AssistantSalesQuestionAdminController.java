package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantSalesQuestionAdminUseCase;
import com.commercefoundry.security.principal.AdminAuthority;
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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 운영 비서")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/assistant/questions")
public class AssistantSalesQuestionAdminController {

    private final AssistantSalesQuestionAdminUseCase useCase;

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
