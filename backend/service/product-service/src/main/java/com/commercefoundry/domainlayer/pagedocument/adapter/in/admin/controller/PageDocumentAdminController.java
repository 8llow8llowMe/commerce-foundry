package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.request.PageDocumentAdminRequests;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageDocumentAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentValidationMessage;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.net.URI;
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

@Tag(name = "[어드민] 페이지 문서", description = "페이지 문서 초안 생성·조회·저장")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(PageDocumentAdminController.PATH)
public class PageDocumentAdminController {
    static final String PATH = "/api/v1/admin/pages";

    private final PageDocumentAdminUseCase pages;

    @Operation(summary = "페이지 문서 초안 생성", description = "고정 slug와 버전 1을 등록합니다. 이미 사용 중인 slug는 409입니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PAGE_DOCUMENT_CREATE")
    @PostMapping
    public ResponseEntity<Response<PageDocumentAdminResponse>> create(
        @AuthenticationPrincipal MemberPrincipal member,
        @Valid @RequestBody PageDocumentAdminRequests.Create request
    ) {
        var draft = pages.create(request.slug(), request.title(), request.documentJson(), member.memberId());
        return ResponseEntity.created(URI.create(PATH + "/" + draft.pageId())).cacheControl(CacheControl.noStore())
            .body(Response.success(draft));
    }

    @Operation(summary = "페이지 최신 초안 조회", description = "페이지의 최신 저장 버전을 조회합니다.")
    @PreAuthorize(AdminAuthority.CATALOG_READ + " and " + AdminAuthority.CATALOG_MANAGE)
    @GetMapping("/{pageId}")
    public ResponseEntity<Response<PageDocumentAdminResponse>> latest(
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(pages.latest(pageId)));
    }

    @Operation(summary = "페이지 초안 저장", description = "제목과 문서를 새 버전으로 저장합니다. 버전 불일치 또는 잠금 경합은 409입니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PAGE_DOCUMENT_SAVE")
    @PutMapping("/{pageId}")
    public ResponseEntity<Response<PageDocumentAdminResponse>> save(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Valid @RequestBody PageDocumentAdminRequests.Save request
    ) {
        var draft = pages.save(pageId, request.expectedVersion(), request.title(), request.documentJson(), member.memberId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(draft));
    }
}
