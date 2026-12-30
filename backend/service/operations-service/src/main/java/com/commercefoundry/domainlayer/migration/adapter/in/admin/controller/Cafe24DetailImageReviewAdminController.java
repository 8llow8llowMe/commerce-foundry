package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageReviewResponse;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationValidationMessage;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageReviewAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 카페24 상세 이미지", description = "등록된 상품 본문의 외부 이미지를 관리 저장소로 가져와 본문에 반영하기")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/jobs/cafe24-detail-image-transfers")
public class Cafe24DetailImageReviewAdminController {

    private final Cafe24DetailImageReviewAdminUseCase useCase;

    @Operation(summary = "저장된 상세 이미지 확인 주소 발급", description = "성공한 가져오기 작업이 비공개로 저장한 이미지 전부의 단기 주소를 발급합니다. "
        + "이 주소의 이미지를 보고 반영할 것을 골라 그 sourceSha256 을 반영 요청에 싣습니다. 주소는 최대 60초 동안 유효한 접근 권한이라 저장하거나 로그 · 분석 도구에 넣지 않습니다. "
        + "가져오기 작업이 없거나 성공하지 않았으면 404(MIGRATION_021), 가져온 이미지가 없으면 409(MIGRATION_022), "
        + "가져오기 결과의 형식이 다르면 409(MIGRATION_023), 가져온 이미지의 보관 기간이 지났으면 410(MIGRATION_030), "
        + "기능이 꺼져 있으면 409(MIGRATION_017), 주소를 만들지 못하면 503(MIGRATION_514)입니다.")
    @PreAuthorize(AdminAuthority.REPORT_READ + " and " + AdminAuthority.CATALOG_READ)
    @AdminAudited(action = "CAFE24_DETAIL_IMAGE_VIEW")
    @PostMapping("/{transferJobId}/image-views")
    public ResponseEntity<Response<Cafe24DetailImageReviewResponse>> issueViews(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "성공한 상세 이미지 가져오기 작업 아이디")
        @PathVariable @Positive(message = MigrationValidationMessage.TRANSFER_JOB_ID_POSITIVE) long transferJobId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.issueViews(transferJobId, member.memberId())));
    }
}
