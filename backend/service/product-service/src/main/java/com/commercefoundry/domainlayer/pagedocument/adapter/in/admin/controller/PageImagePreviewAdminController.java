package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentValidationMessage;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageImageAdminUseCase;
import com.commercefoundry.security.principal.AdminAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.Positive;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 페이지 이미지 관리자 미리보기 (#75). 봉투가 아니라 이미지 바이트로 답하므로 업로드 컨트롤러와 나눠 오류 처리
 * ({@code PageImagePreviewAdminExceptionHandler} — 요청의 Accept 가 이미지뿐이어도 JSON 봉투)를 이 컨트롤러에만 건다.
 */
@Tag(name = "[어드민] 페이지 이미지", description = "페이지 문서 이미지 업로드 발급·확정과 관리자 미리보기")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(PageImageAdminController.PATH)
public class PageImagePreviewAdminController {
    /** 인증된 관리자 응답이라 공유 캐시 · 브라우저 저장을 막고, 이미지 MIME 을 문서로 해석하지 않게 한다. */
    static final String PREVIEW_CACHE_CONTROL = "private, no-store";
    static final String PREVIEW_CONTENT_SECURITY_POLICY = "sandbox";

    private final PageImageAdminUseCase images;

    /**
     * 자산 확인 · 객체 읽기 실패(404 · 503)는 아무것도 쓰기 전에 던져 JSON 봉투로 나간다. 성공하면 상태 · 헤더 · 바이트를 동기로 다 쓴 뒤
     * 미리보기를 닫아 동시 읽기 자리를 돌려준다 — 바이트가 응답에 쓰이는 동안에도 동시 미리보기 수가 묶인다.
     */
    @Operation(summary = "페이지 이미지 관리자 미리보기", description = "페이지에 확정한 이미지 원본을 반환합니다. 다른 페이지의 자산은 404입니다.")
    @ApiResponse(responseCode = "200", description = "확정 MIME 의 이미지 바이트",
        content = @Content(mediaType = "image/*", schema = @Schema(type = "string", format = "binary")))
    @PreAuthorize(AdminAuthority.CATALOG_READ + " and " + AdminAuthority.CATALOG_MANAGE)
    @GetMapping("/assets/{assetId}")
    public void preview(
        @Parameter(description = "페이지 아이디")
        @PathVariable @Positive(message = PageDocumentValidationMessage.PAGE_ID_POSITIVE) long pageId,
        @Parameter(description = "페이지 이미지 자산 아이디 (소문자 UUID)") @PathVariable String assetId,
        HttpServletResponse response
    ) throws IOException {
        try (var preview = images.preview(pageId, assetId)) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(preview.contentType());
            response.setContentLength(preview.bytes().length);
            response.setHeader(HttpHeaders.CACHE_CONTROL, PREVIEW_CACHE_CONTROL);
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Content-Security-Policy", PREVIEW_CONTENT_SECURITY_POLICY);
            response.getOutputStream().write(preview.bytes());
            response.flushBuffer();
        }
    }
}
