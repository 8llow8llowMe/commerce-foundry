package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request.AssistantSalesInquirySubmitRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquiryResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquirySubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantSalesInquiryAdminUseCase;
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
@RequestMapping(AssistantSalesInquiryAdminController.PATH)
public class AssistantSalesInquiryAdminController {

    static final String PATH = "/api/v1/admin/assistant/sales-inquiries";

    private final AssistantSalesInquiryAdminUseCase useCase;

    @Operation(summary = "매출 문장 문의 접수",
        description = "매출 질문 한 문장을 접수하고 202와 조회 경로(Location)를 반환합니다. 어제까지의 순매출 · 많이 팔린 상품 · 카테고리별 매출을 최대 31일 범위로 답합니다. "
            + "같은 Idempotency-Key와 같은 문장으로 진행 중인 문의가 있으면 그 문의를 replayed=true로 돌려주고, 문장이 다르면 409입니다. "
            + "전화번호 · 주소 · 계좌번호처럼 보이는 표현이 있으면 400이고, 접수가 꺼져 있거나 AI가 준비되지 않았으면 503입니다.")
    @PreAuthorize(AdminAuthority.REPORT_READ)
    @AdminAudited(action = "ASSISTANT_SALES_INQUIRY_SUBMIT")
    @PostMapping
    public ResponseEntity<Response<AssistantSalesInquirySubmitResponse>> submit(
        @AuthenticationPrincipal MemberPrincipal principal,
        // 필수지만 required=false 로 받는다 — 누락 · 형식 오류(400)보다 권한 확인(403)이 먼저 오도록 Facade 가 검증한다
        @Parameter(description = "같은 질문을 다시 보낼 때 쓰는 UUID (필수, 대소문자 무관)", required = true, example = "11f0a000-0000-4000-8000-000000000001")
        @RequestHeader(value = "Idempotency-Key", required = false) String requestKey,
        @RequestBody(required = false) AssistantSalesInquirySubmitRequest request
    ) {
        var response = useCase.submit(principal, AssistantSalesInquirySubmitRequest.toCommand(requestKey, request));
        return ResponseEntity.accepted().location(URI.create(PATH + "/" + response.inquiryId()))
            .cacheControl(CacheControl.noStore()).body(Response.success(response));
    }

    @Operation(summary = "본인 매출 문장 문의 조회",
        description = "본인이 접수한 문의의 상태와 답을 반환합니다. 답할 수 없는 질문도 완료(SUCCEEDED)이며 answer.kind가 UNSUPPORTED입니다. "
            + "순위와 카테고리 금액은 환불을 빼지 않은 주문 금액이고, 순매출은 취소와 환불을 뺀 금액입니다.")
    @PreAuthorize(AdminAuthority.REPORT_READ)
    @GetMapping("/{inquiryId}")
    public ResponseEntity<Response<AssistantSalesInquiryResponse>> get(
        @AuthenticationPrincipal MemberPrincipal principal,
        @Parameter(description = "문의 아이디", example = "9250000000000001")
        @PathVariable String inquiryId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.get(principal, inquiryId)));
    }
}
