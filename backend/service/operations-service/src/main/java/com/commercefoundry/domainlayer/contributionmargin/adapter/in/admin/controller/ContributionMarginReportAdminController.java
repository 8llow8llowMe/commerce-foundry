package com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportAcceptedResponse;
import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportValidationMessage;
import com.commercefoundry.domainlayer.contributionmargin.application.port.in.ContributionMarginReportAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.shared.commerce.CurrencyCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 공헌이익 리포트", description = "결제 승인 기간의 공헌이익 리포트 생성 요청")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/reports/contribution-margins")
public class ContributionMarginReportAdminController {

    private final ContributionMarginReportAdminUseCase useCase;

    @Operation(
        summary = "공헌이익 리포트 생성 요청",
        description = "마감된 UTC 승인 구간 [from, to)를 최대 31일로 확정하고 202와 기존 작업 상세 경로를 반환합니다. "
            + "같은 요청자의 활성 작업은 같은 UUID와 조건으로 재요청하면 재사용합니다. 실행기가 준비되지 않으면 503입니다."
    )
    @PreAuthorize(AdminAuthority.REPORT_MANAGE + " and " + AdminAuthority.COST_READ)
    @AdminAudited(action = "CONTRIBUTION_MARGIN_REPORT_REGISTER")
    @PostMapping
    public ResponseEntity<Response<ContributionMarginReportAcceptedResponse>> register(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "같은 요청을 다시 보낼 때 사용하는 UUID")
        @RequestHeader("Idempotency-Key")
        @Pattern(regexp = ContributionMarginReportValidationMessage.UUID_PATTERN, message = ContributionMarginReportValidationMessage.REQUEST_KEY)
        String requestKey,
        @Parameter(description = "승인 구간 시작 시각(포함, 마이크로초 이내)", example = "2026-11-01T00:00:00Z") @RequestParam Instant from,
        @Parameter(description = "승인 구간 종료 시각(미포함, 마이크로초 이내)", example = "2026-12-01T00:00:00Z") @RequestParam Instant to,
        @Parameter(description = "판매 통화. 생략하면 전체 통화", example = "KRW")
        @RequestParam(required = false) CurrencyCode currency
    ) {
        ContributionMarginReportAcceptedResponse receipt = useCase.register(member.memberId(), requestKey, from, to, currency);
        return ResponseEntity.accepted().location(URI.create("/api/v1/admin/jobs/" + receipt.jobId()))
            .cacheControl(CacheControl.noStore()).body(Response.success(receipt));
    }
}
