package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request.Cafe24PreflightRegisterRequest;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24PreflightRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24PreflightRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24PreflightAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 카페24 상품 사전 검증", description = "비공개 영역에 준비한 합성 CSV를 검사")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/jobs/cafe24-product-preflights")
public class Cafe24PreflightAdminController {

    private final Cafe24PreflightAdminUseCase useCase;

    @Operation(summary = "카페24 상품 CSV 사전 검증 요청", description = "검사 작업 아이디를 반환합니다. 진행과 결과는 어드민 작업 API에서 확인합니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE + " and " + AdminAuthority.REPORT_READ)
    @AdminAudited(action = "CAFE24_PRODUCT_PREFLIGHT_REGISTER")
    @PostMapping
    public ResponseEntity<Response<Cafe24PreflightRegisteredResponse>> register(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "요청 키(16~80자). 같은 키·입력의 활성 작업은 재사용하며, 완료 후에는 새로 등록합니다. "
            + "활성 작업의 입력 파일 또는 인코딩이 다르면 409(MIGRATION_009)입니다.")
        @RequestHeader("Idempotency-Key")
        @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{15,79}", message = MigrationValidationMessage.REQUEST_KEY_PATTERN) String requestKey,
        @Valid @RequestBody Cafe24PreflightRegisterRequest request
    ) {
        var files = request.files() == null ? null
            : new Cafe24PreflightRegisterCommand.Files(request.files().productSourceId(), request.files().skuSourceId());
        var accepted = useCase.register(new Cafe24PreflightRegisterCommand(member.memberId(), requestKey, request.sourceId(), request.encoding(), files));
        return ResponseEntity.accepted().location(URI.create("/api/v1/admin/jobs/" + accepted.jobId()))
            .cacheControl(CacheControl.noStore()).body(Response.success(accepted));
    }
}
