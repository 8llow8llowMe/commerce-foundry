package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.request.PageDocumentAdminRequests;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageDocumentAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PagePublicationAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageVersionAdminSummary;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentValidationMessage;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 페이지 문서", description = "페이지 문서 초안·버전 이력·게시와 초안 복원")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(PageDocumentAdminController.PATH)
public class PageDocumentAdminController {
    static final String PATH = "/api/v1/admin/pages";
    private static final int MAX_PAGE_SIZE = 100;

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

    @Operation(summary = "페이지 버전 이력 조회", description = "문서 본문을 제외한 버전 정보를 최신 번호부터 조회합니다.")
    @PreAuthorize(AdminAuthority.CATALOG_READ + " and " + AdminAuthority.CATALOG_MANAGE)
    @GetMapping("/{pageId}/versions")
    public ResponseEntity<Response<PageResponse<PageVersionAdminSummary>>> versionHistory(
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Parameter(description = "페이지 번호 (0부터)")
        @RequestParam(defaultValue = "0") @PositiveOrZero(message = PageDocumentValidationMessage.HISTORY_PAGE_MIN) int page,
        @Parameter(description = "페이지 크기 (1~100)")
        @RequestParam(defaultValue = "20")
        @Min(value = 1, message = PageDocumentValidationMessage.HISTORY_SIZE_RANGE)
        @Max(value = MAX_PAGE_SIZE, message = PageDocumentValidationMessage.HISTORY_SIZE_RANGE) int size
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(pages.versionHistory(pageId, page, size)));
    }

    @Operation(summary = "페이지의 저장 버전 조회", description = "지정한 페이지에 저장된 버전의 문서 원문을 조회합니다.")
    @PreAuthorize(AdminAuthority.CATALOG_READ + " and " + AdminAuthority.CATALOG_MANAGE)
    @GetMapping("/{pageId}/versions/{version}")
    public ResponseEntity<Response<PageDocumentAdminResponse>> version(
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Parameter(description = "페이지에 귀속된 버전 번호")
        @PathVariable @Positive(message = PageDocumentValidationMessage.HISTORY_VERSION_POSITIVE) int version
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(pages.version(pageId, version)));
    }

    @Operation(summary = "페이지 최신 초안 게시", description = "확인한 최신 문서 버전을 게시합니다. 기존 게시의 반복은 최초 기록을 반환합니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PAGE_DOCUMENT_PUBLISH")
    @PostMapping("/{pageId}/publication")
    public ResponseEntity<Response<PagePublicationAdminResponse>> publish(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Valid @RequestBody PageDocumentAdminRequests.VersionCondition request
    ) {
        var publication = pages.publish(pageId, request.expectedVersion(), member.memberId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(publication));
    }

    @Operation(summary = "페이지 게시 이력 조회", description = "게시한 문서 버전의 메타데이터를 최신 번호부터 조회합니다.")
    @PreAuthorize(AdminAuthority.CATALOG_READ + " and " + AdminAuthority.CATALOG_MANAGE)
    @GetMapping("/{pageId}/publications")
    public ResponseEntity<Response<PageResponse<PagePublicationAdminResponse>>> publications(
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Parameter(description = "페이지 번호 (0부터)")
        @RequestParam(defaultValue = "0") @PositiveOrZero(message = PageDocumentValidationMessage.HISTORY_PAGE_MIN) int page,
        @Parameter(description = "페이지 크기 (1~100)")
        @RequestParam(defaultValue = "20")
        @Min(value = 1, message = PageDocumentValidationMessage.HISTORY_SIZE_RANGE)
        @Max(value = MAX_PAGE_SIZE, message = PageDocumentValidationMessage.HISTORY_SIZE_RANGE) int size
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(pages.publicationHistory(pageId, page, size)));
    }

    @Operation(summary = "게시본을 새 초안으로 복원", description = "동일 페이지의 게시본을 최신 초안으로 복원합니다. 이미 최신 초안이면 기존 버전을 반환합니다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PAGE_DOCUMENT_RESTORE")
    @PostMapping("/{pageId}/publications/{version}/restoration")
    public ResponseEntity<Response<PageDocumentAdminResponse>> restorePublication(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Parameter(description = "복원할 게시 문서 버전")
        @PathVariable @Positive(message = PageDocumentValidationMessage.HISTORY_VERSION_POSITIVE) int version,
        @Valid @RequestBody PageDocumentAdminRequests.VersionCondition request
    ) {
        var draft = pages.restorePublication(pageId, version, request.expectedVersion(), member.memberId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(draft));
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
