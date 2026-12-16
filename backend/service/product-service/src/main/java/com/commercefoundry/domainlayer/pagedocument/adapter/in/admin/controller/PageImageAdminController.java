package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.request.PageDocumentAdminRequests;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageImageAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentValidationMessage;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageImageAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 페이지 이미지", description = "페이지 문서 이미지 업로드 발급·확정과 관리자 미리보기")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(PageImageAdminController.PATH)
public class PageImageAdminController {
    static final String PATH = "/api/v1/admin/pages/{pageId}";

    private final PageImageAdminUseCase images;

    @Operation(summary = "페이지 이미지 업로드 발급", description = "1바이트~10MiB의 JPEG · PNG · WebP. 응답의 메서드 · 헤더로 PUT 한 뒤 확정 API를 호출합니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PAGE_IMAGE_UPLOAD_ISSUE")
    @PostMapping("/image-uploads")
    public ResponseEntity<Response<PageImageAdminResponse.UploadTicket>> issue(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Valid @RequestBody PageDocumentAdminRequests.ImageUpload request
    ) {
        var ticket = images.issue(pageId, member.memberId(), request.contentType(), request.contentLength());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(Response.success(ticket));
    }

    @Operation(summary = "페이지 이미지 업로드 확정",
        description = "JWT 운영자가 이 페이지에 올린 원본을 검증해 페이지 이미지로 확정합니다. 같은 키의 재확정은 같은 자산을 반환합니다. 본문은 없습니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PAGE_IMAGE_UPLOAD_CONFIRM")
    @PostMapping("/image-uploads/{uploadKey}/confirm")
    public ResponseEntity<Response<PageImageAdminResponse.Confirmed>> confirm(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Parameter(description = "발급받은 업로드 키 (UUID.확장자)")
        @PathVariable @Pattern(regexp = PageDocumentValidationMessage.UPLOAD_KEY_REGEX, message = PageDocumentValidationMessage.UPLOAD_KEY_FORMAT) String uploadKey
    ) {
        var confirmed = images.confirm(pageId, member.memberId(), uploadKey);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(confirmed));
    }
}
