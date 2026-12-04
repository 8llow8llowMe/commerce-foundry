package com.commercefoundry.domainlayer.storetheme.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.storetheme.adapter.in.admin.dto.request.StoreThemeAdminRequests;
import com.commercefoundry.domainlayer.storetheme.adapter.in.admin.dto.response.StoreThemeAdminResponses;
import com.commercefoundry.domainlayer.storetheme.application.port.in.StoreThemeAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 스토어 테마", description = "테마 프리셋, 초안, 게시와 이력 복구")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/store/theme")
public class StoreThemeAdminController {
    private final StoreThemeAdminUseCase useCase;

    @Operation(summary = "테마 초안과 선택 가능한 프리셋 조회")
    @PreAuthorize(AdminAuthority.SETTINGS_READ)
    @GetMapping
    public ResponseEntity<Response<StoreThemeAdminResponses.Detail>> detail() {
        return ok(useCase.detail());
    }

    @Operation(summary = "테마 초안 전체 교체", description = "색 프리셋 또는 대비를 만족하는 전체 HEX 토큰과 선택 글꼴 프리셋을 저장합니다.")
    @PreAuthorize(AdminAuthority.SETTINGS_MANAGE)
    @AdminAudited(action = "STORE_THEME_DRAFT_SAVE")
    @PutMapping
    public ResponseEntity<Response<StoreThemeAdminResponses.Detail>> save(
        @AuthenticationPrincipal MemberPrincipal member, @RequestBody StoreThemeAdminRequests.Draft request
    ) {
        return ok(useCase.save(member.memberId(), request.toCommand()));
    }

    @Operation(summary = "현재 초안 게시", description = "편집 버전이 일치할 때 게시합니다. 같은 토큰은 게시 이력을 추가하지 않습니다.")
    @PreAuthorize(AdminAuthority.SETTINGS_MANAGE)
    @AdminAudited(action = "STORE_THEME_PUBLISH")
    @PostMapping("/publication")
    public ResponseEntity<Response<StoreThemeAdminResponses.Detail>> publish(
        @AuthenticationPrincipal MemberPrincipal member, @RequestBody StoreThemeAdminRequests.Version request
    ) {
        return ok(useCase.publish(member.memberId(), request.version()));
    }

    @Operation(summary = "테마 게시 이력 조회", description = "게시 번호 내림차순으로 반환합니다.")
    @PreAuthorize(AdminAuthority.SETTINGS_READ)
    @GetMapping("/history")
    public ResponseEntity<Response<PageResponse<StoreThemeAdminResponses.Publication>>> history(
        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size
    ) {
        return ok(useCase.history(page, size));
    }

    @Operation(summary = "이전 게시본을 초안으로 복구", description = "복구 후 게시 요청을 보내야 고객에게 반영됩니다.")
    @PreAuthorize(AdminAuthority.SETTINGS_MANAGE)
    @AdminAudited(action = "STORE_THEME_DRAFT_RESTORE")
    @PostMapping("/history/{revision}/restoration")
    public ResponseEntity<Response<StoreThemeAdminResponses.Detail>> restore(
        @AuthenticationPrincipal MemberPrincipal member, @PathVariable long revision, @RequestBody StoreThemeAdminRequests.Version request
    ) {
        return ok(useCase.restore(member.memberId(), request.version(), revision));
    }

    private <T> ResponseEntity<Response<T>> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(data));
    }
}
