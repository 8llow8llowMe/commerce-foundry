package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request.Cafe24DetailImageApplyRegisterRequest;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageApplyAdminUseCase;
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
@RequestMapping("/api/v1/admin/jobs/cafe24-detail-image-applications")
public class Cafe24DetailImageApplyAdminController {

    private final Cafe24DetailImageApplyAdminUseCase useCase;

    @Operation(summary = "카페24 상세 이미지 반영 요청", description = "성공한 가져오기 작업의 이미지 가운데 고른 것만 공개하고 상품 본문에 반영하는 작업을 등록합니다. "
        + "확인 주소 발급 API로 고를 이미지를 본 뒤 요청합니다. 목록이 없으면 전부로 보지 않고 400(MIGRATION_109)으로 거절합니다. "
        + "고르지 않은 이미지는 비공개로 남고 본문의 원본 주소도 그대로입니다. 진행과 결과는 어드민 작업 API에서 확인합니다. "
        + "가져오기 작업이 없거나 성공하지 않았으면 404(MIGRATION_021), 가져온 이미지가 없으면 409(MIGRATION_022), "
        + "가져오기 결과를 승인 자료로 쓸 수 없으면 409(MIGRATION_023), 이 작업이 저장하지 않은 이미지를 고르면 409(MIGRATION_033), "
        + "가져온 이미지의 보관 기간이 지났으면 410(MIGRATION_030), "
        + "기능이 꺼져 있으면 409(MIGRATION_017)입니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE + " and " + AdminAuthority.CATALOG_READ + " and " + AdminAuthority.REPORT_READ)
    @AdminAudited(action = "CAFE24_DETAIL_IMAGE_APPLY_REGISTER")
    @PostMapping
    public ResponseEntity<Response<Cafe24DetailImageApplyRegisteredResponse>> register(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "요청 키(16~80자). 같은 요청자가 같은 키·가져오기 작업·이미지로 다시 보내면 활성 작업을 재사용하며, 완료 후에는 새로 등록합니다. "
            + "키의 범위는 상품별입니다. 같은 상품에 같은 키로 가져오기 작업이나 이미지를 바꿔 보내면 409(MIGRATION_032), "
            + "같은 상품의 다른 반영 요청이 진행 중이면 409(MIGRATION_024)입니다.")
        @RequestHeader("Idempotency-Key")
        @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{15,79}", message = MigrationValidationMessage.REQUEST_KEY_PATTERN) String requestKey,
        @Valid @RequestBody Cafe24DetailImageApplyRegisterRequest request
    ) {
        var accepted = useCase.register(new Cafe24DetailImageApplyRegisterCommand(
            member.memberId(), requestKey, request.transferJobId(), request.sourceSha256s()));
        return ResponseEntity.accepted().location(URI.create("/api/v1/admin/jobs/" + accepted.jobId()))
            .cacheControl(CacheControl.noStore()).body(Response.success(accepted));
    }
}
