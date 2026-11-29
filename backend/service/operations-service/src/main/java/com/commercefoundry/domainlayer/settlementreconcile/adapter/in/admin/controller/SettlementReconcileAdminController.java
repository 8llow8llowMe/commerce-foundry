package com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.request.SettlementReconcileJobsRequest;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.response.SettlementReconcileJobsResponse;
import com.commercefoundry.domainlayer.settlementreconcile.application.command.SettlementReconcileRegisterCommand;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.in.SettlementReconcileAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 정산 재대사", description = "지난 기간의 PG 정산 대사를 다시 돌리는 작업 등록")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/settlement-reconcile-jobs")
public class SettlementReconcileAdminController {
    private final SettlementReconcileAdminUseCase useCase;

    @Operation(summary = "정산 재대사 등록",
        description = "시작일 ~ 종료일(어제까지 · 오늘로부터 90일 전부터)의 PG 매출일을 7일 이하 묶음으로 나눠 작업을 등록한다. 최신 묶음이 먼저다. "
            + "같은 묶음의 진행 중 작업이 있으면 새로 만들지 않고 그 작업을 돌려준다. 진행 · 결과는 작업 조회 API(/api/v1/admin/jobs/{jobId})로 본다. "
            + "정산 대사가 꺼져 있으면 409 SETTLEMENT_RECONCILE_001이다.")
    @PreAuthorize(AdminAuthority.SETTLEMENT_MANAGE)
    @AdminAudited(action = "SETTLEMENT_RECONCILE_REQUEST")
    @PostMapping
    public ResponseEntity<Response<SettlementReconcileJobsResponse>> register(
        @AuthenticationPrincipal MemberPrincipal member, @Valid @RequestBody SettlementReconcileJobsRequest request
    ) {
        var command = new SettlementReconcileRegisterCommand(member.memberId(), request.from(), request.to());
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(Response.success(useCase.register(command)));
    }
}
