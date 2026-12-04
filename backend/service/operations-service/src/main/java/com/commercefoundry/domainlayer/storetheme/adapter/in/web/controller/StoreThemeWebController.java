package com.commercefoundry.domainlayer.storetheme.adapter.in.web.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.storetheme.adapter.in.web.dto.response.StoreThemeWebResponse;
import com.commercefoundry.domainlayer.storetheme.application.port.in.StoreThemeWebUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

@Tag(name = "스토어 테마", description = "스토어프론트에 적용할 게시 토큰 조회")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/store/theme")
public class StoreThemeWebController {
    private static final CacheControl CACHE = CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic();
    private final StoreThemeWebUseCase useCase;

    @Operation(summary = "게시된 테마 조회", description = "첫 게시 전에는 빈 토큰을 반환합니다. ETag 조건부 요청을 지원합니다.")
    @PreAuthorize("permitAll()")
    @GetMapping
    public ResponseEntity<Response<StoreThemeWebResponse>> published(WebRequest request) {
        var published = useCase.published();
        if (request.checkNotModified(published.etag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).cacheControl(CACHE).eTag(published.etag()).build();
        }
        return ResponseEntity.ok().cacheControl(CACHE).eTag(published.etag()).body(Response.success(published.content()));
    }
}
