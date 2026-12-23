package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request.Cafe24DetailImageTransferRegisterRequest;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageTransferRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageTransferAdminUseCase;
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

@Tag(name = "[어드민] 카페24 상세 이미지", description = "등록된 상품 본문의 외부 이미지를 관리 저장소로 가져와 본문에 반영하기")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/jobs/cafe24-detail-image-transfers")
public class Cafe24DetailImageTransferAdminController {

    private final Cafe24DetailImageTransferAdminUseCase useCase;

    @Operation(summary = "카페24 상세 이미지 가져오기 요청", description = "가져오기 작업 아이디를 반환합니다. 상품 본문은 바꾸지 않습니다. "
        + "진행과 결과 파일은 어드민 작업 API에서 확인합니다. 기능이 꺼져 있으면 409(MIGRATION_017)입니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE + " and " + AdminAuthority.REPORT_READ)
    @AdminAudited(action = "CAFE24_DETAIL_IMAGE_TRANSFER_REGISTER")
    @PostMapping
    public ResponseEntity<Response<Cafe24DetailImageTransferRegisteredResponse>> register(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "요청 키(16~80자). 같은 요청자가 같은 키·상품으로 다시 보내면 활성 작업을 재사용하며, 완료 후에는 새로 등록합니다. "
            + "같은 상품의 다른 요청이 진행 중이면 409(MIGRATION_018)입니다. "
            + "키의 범위는 상품별이라 같은 키를 다른 상품에 쓰면 별개의 작업이 등록됩니다.")
        @RequestHeader("Idempotency-Key")
        @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{15,79}", message = MigrationValidationMessage.REQUEST_KEY_PATTERN) String requestKey,
        @Valid @RequestBody Cafe24DetailImageTransferRegisterRequest request
    ) {
        var accepted = useCase.register(new Cafe24DetailImageTransferRegisterCommand(member.memberId(), requestKey, request.productId()));
        return ResponseEntity.accepted().location(URI.create("/api/v1/admin/jobs/" + accepted.jobId()))
            .cacheControl(CacheControl.noStore()).body(Response.success(accepted));
    }
}
