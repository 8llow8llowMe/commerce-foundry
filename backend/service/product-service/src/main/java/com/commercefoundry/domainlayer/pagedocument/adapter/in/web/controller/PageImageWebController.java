package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.controller;

import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageImageWebUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 익명 게시 이미지 (#75). 봉투가 아니라 이미지 바이트로 답하므로 게시 문서 컨트롤러와 나눠 오류 처리
 * ({@code PageImageWebExceptionHandler} — 요청의 Accept 가 이미지뿐이어도 JSON 봉투 + {@code no-store})를 이 컨트롤러에만 건다.
 */
@Tag(name = "페이지", description = "고객이 읽을 수 있는 게시 문서")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/pages")
public class PageImageWebController {
    /**
     * 현재 게시본의 참조는 재게시로 바뀐다. CDN 퍼지를 두지 않으므로 브라우저 · BFF · CDN 사본이 남는 최대 시간(회수 목표 5분, 2026-12-16 결정)이다.
     * 임대를 받은 뒤에만 쓴다 — 실패 응답에 남으면 오류가 공유 캐시에 붙는다.
     */
    static final String PUBLIC_CACHE_CONTROL = "public, max-age=300";
    /** 이미지 MIME 을 문서로 해석하지 않게 한다. 관리자 미리보기와 같다. */
    static final String CONTENT_SECURITY_POLICY = "sandbox";

    private final PageImageWebUseCase images;

    /**
     * 판정 · 객체 읽기 실패(400 · 404 · 503)는 아무것도 쓰기 전에 던져 JSON 봉투로 나간다. 성공하면 상태 · 헤더 · 바이트를 동기로 다 쓴 뒤
     * 임대를 닫아 동시 읽기 자리를 돌려준다 — 바이트가 응답에 쓰이는 동안에도 메모리 상한이 묶인다.
     */
    @Operation(summary = "페이지 게시 이미지 조회",
        description = "로그인 없이 현재 게시본이 참조하는 이미지 원본을 반환한다. 미게시·이전 게시본에만 있는 이미지·다른 페이지 이미지는 404다.")
    @ApiResponse(responseCode = "200", description = "확정 MIME 의 이미지 바이트 (Cache-Control: public, max-age=300)",
        content = @Content(mediaType = "image/*", schema = @Schema(type = "string", format = "binary")))
    @PreAuthorize("permitAll()")
    @GetMapping("/{slug}/assets/{assetId}")
    public void getPublishedImage(
        @Parameter(description = "페이지 slug") @PathVariable String slug,
        @Parameter(description = "페이지 이미지 자산 아이디 (소문자 UUID)") @PathVariable String assetId,
        HttpServletResponse response
    ) throws IOException {
        try (var image = images.getPublishedImage(slug, assetId)) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(image.contentType());
            response.setContentLength(image.bytes().length);
            response.setHeader(HttpHeaders.CACHE_CONTROL, PUBLIC_CACHE_CONTROL);
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY);
            response.getOutputStream().write(image.bytes());
            response.flushBuffer();
        }
    }
}
