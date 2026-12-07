package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageDocumentWebResponse;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentWebUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "페이지", description = "고객이 읽을 수 있는 게시 문서")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/pages")
public class PageDocumentWebController {
    private final PageDocumentWebUseCase pages;

    @Operation(summary = "페이지 게시본 조회",
        description = "로그인 없이 마지막 게시 문서의 저장 원문을 조회한다. 페이지가 없거나 미게시 상태면 404다.")
    @PreAuthorize("permitAll()")
    @GetMapping("/{slug}")
    public ResponseEntity<Response<PageDocumentWebResponse>> getPublishedDocument(
        @Parameter(description = "페이지 slug") @PathVariable String slug
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(pages.getPublishedDocument(slug)));
    }
}
