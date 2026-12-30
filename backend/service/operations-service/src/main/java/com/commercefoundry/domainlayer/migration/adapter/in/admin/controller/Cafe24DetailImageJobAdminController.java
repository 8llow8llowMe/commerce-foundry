package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyJobResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferJobResponse;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageJobAdminUseCase;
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

@Tag(name = "[어드민] 카페24 상세 이미지", description = "등록된 상품 본문의 외부 이미지를 관리 저장소로 가져와 본문에 반영하기")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/jobs")
public class Cafe24DetailImageJobAdminController {

    private final Cafe24DetailImageJobAdminUseCase useCase;

    @Operation(summary = "카페24 상세 이미지 가져오기 작업의 상품 조회", description = "작업 상태와 무관하게 대상 상품 아이디를 돌려줍니다. "
        + "상태와 실패 안내는 어드민 작업 API에서 확인합니다. 상세 이미지 가져오기 작업이 아니면 404(MIGRATION_034)입니다.")
    @PreAuthorize(AdminAuthority.REPORT_READ + " and " + AdminAuthority.CATALOG_READ)
    @GetMapping("/cafe24-detail-image-transfers/{transferJobId}")
    public ResponseEntity<Response<Cafe24DetailImageTransferJobResponse>> getTransferJob(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상세 이미지 가져오기 작업 아이디") @PathVariable long transferJobId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.getTransferJob(transferJobId, member.memberId())));
    }

    @Operation(summary = "카페24 상세 이미지 반영 작업의 상품 · 결과 조회", description = "대상 상품과 고른 이미지 수는 작업 상태와 무관하게, "
        + "결과 구분과 바뀐 이미지 수는 성공한 작업에만 돌려줍니다. 성공했어도 새로 바뀐 이미지가 없을 수 있으므로 결과 구분을 함께 보여 줍니다. "
        + "상세 이미지 반영 작업이 아니면 404(MIGRATION_034)입니다.")
    @PreAuthorize(AdminAuthority.REPORT_READ + " and " + AdminAuthority.CATALOG_READ)
    @GetMapping("/cafe24-detail-image-applications/{applyJobId}")
    public ResponseEntity<Response<Cafe24DetailImageApplyJobResponse>> getApplyJob(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상세 이미지 반영 작업 아이디") @PathVariable long applyJobId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.getApplyJob(applyJobId, member.memberId())));
    }
}
