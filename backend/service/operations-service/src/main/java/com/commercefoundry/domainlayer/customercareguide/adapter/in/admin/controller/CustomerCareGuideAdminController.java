package com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.dto.request.CustomerCareGuideAdminRequests;
import com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.dto.response.CustomerCareGuideAdminResponse;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideValidationMessage;
import com.commercefoundry.domainlayer.customercareguide.application.port.in.CustomerCareGuideAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 고객 안내", description = "언어별 배송 기간·교환 및 반품 안내 초안 저장과 게시")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/store/customer-care-guides/{locale}")
public class CustomerCareGuideAdminController {

    private final CustomerCareGuideAdminUseCase useCase;

    @Operation(summary = "고객 안내 편집 상태 조회", description = "최초 등록 전에도 언어와 초기 편집 상태를 반환합니다.")
    @PreAuthorize(AdminAuthority.SETTINGS_READ)
    @GetMapping
    public ResponseEntity<Response<CustomerCareGuideAdminResponse>> detail(
        @Parameter(description = "언어 제어 코드", schema = @Schema(allowableValues = {"ko", "en"}))
        @PathVariable @Pattern(regexp = CustomerCareGuideValidationMessage.LOCALE_PATTERN, message = CustomerCareGuideValidationMessage.LOCALE)
        String locale
    ) {
        return ok(useCase.detail(locale));
    }

    @Operation(summary = "고객 안내 초안 저장", description = "해당 언어의 두 초안 필드를 교체합니다. 공개 게시본은 유지합니다.")
    @PreAuthorize(AdminAuthority.SETTINGS_MANAGE)
    @AdminAudited(action = "CUSTOMER_CARE_GUIDE_DRAFT_SAVE")
    @PutMapping("/draft")
    public ResponseEntity<Response<CustomerCareGuideAdminResponse>> saveDraft(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "언어 제어 코드", schema = @Schema(allowableValues = {"ko", "en"}))
        @PathVariable @Pattern(regexp = CustomerCareGuideValidationMessage.LOCALE_PATTERN, message = CustomerCareGuideValidationMessage.LOCALE)
        String locale,
        @Valid @RequestBody CustomerCareGuideAdminRequests.Draft request
    ) {
        return ok(useCase.saveDraft(member.memberId(), request.toCommand(locale)));
    }

    @Operation(summary = "검토한 고객 안내 게시", description = "편집 버전이 일치하고 한 항목 이상 작성한 초안을 명시적으로 게시합니다.")
    @PreAuthorize(AdminAuthority.SETTINGS_MANAGE)
    @AdminAudited(action = "CUSTOMER_CARE_GUIDE_PUBLISH")
    @PostMapping("/publish")
    public ResponseEntity<Response<CustomerCareGuideAdminResponse>> publish(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "언어 제어 코드", schema = @Schema(allowableValues = {"ko", "en"}))
        @PathVariable @Pattern(regexp = CustomerCareGuideValidationMessage.LOCALE_PATTERN, message = CustomerCareGuideValidationMessage.LOCALE)
        String locale,
        @Valid @RequestBody CustomerCareGuideAdminRequests.Publish request
    ) {
        return ok(useCase.publish(member.memberId(), request.toCommand(locale)));
    }

    private static ResponseEntity<Response<CustomerCareGuideAdminResponse>> ok(CustomerCareGuideAdminResponse response) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(response));
    }
}
