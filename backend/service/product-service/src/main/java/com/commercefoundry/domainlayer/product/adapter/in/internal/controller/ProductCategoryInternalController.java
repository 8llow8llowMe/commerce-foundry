package com.commercefoundry.domainlayer.product.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import com.commercefoundry.domainlayer.product.application.port.in.ProductCategoryInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 리포트용 상품 대표 카테고리 벌크 조회(#220 PR2) — operations-service 리포트가 상품별 매출을 대표 카테고리 · 최상위 카테고리로 묶는다.
 * 규칙은 {@code api-design-guide.md} §1-3 서비스 간 벌크 조회 그대로다(1~100개 · 중복 합침 · 없는 아이디 뺌 · 요청 순서 · in 절 벌크).
 *
 * <p>호출자는 operations-service 하나다 — 그 밖의 서비스 · 회원 권한은 403(닫힌 쪽). 권한 · 검증 순서는 {@code SkuInternalController} 와 같다:
 * 서비스 토큰이 없거나 틀리면 internal 체인이 401({@code SECURITY_007}), 인증을 통과한 뒤에는 메서드 검증이 {@code @PreAuthorize} 보다 먼저 돈다.
 * 클래스에 {@code @Validated} 를 달지 않는다 ({@code coding-conventions.md} §8-2). 검증 코드는 SKU 벌크 조회와 같은 {@code PRODUCT_103~105 · 198 · 199} 다.
 *
 * <p>카테고리 이름 · 계층은 어드민이 언제든 바꾸므로 응답을 캐시하지 않는다({@code no-store}).
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/products")
public class ProductCategoryInternalController {

    /** 한 번에 받는 아이디 상한 — 중복을 포함한 원문 개수로 센다 ({@code api-design-guide.md} §1-3). */
    private static final int MAX_IDS = 100;

    private final ProductCategoryInternalUseCase productCategoryInternalUseCase;

    /** 상단 메뉴 게시 검증 (#599). 숨김 여부와 무관하게 존재하는 카테고리 아이디를 조회한다. */
    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping("/categories/existing")
    public ResponseEntity<Response<List<String>>> existingCategoryIds(
        @RequestParam
        @NotEmpty(message = ProductValidationMessage.IDS_REQUIRED)
        @Size(max = MAX_IDS, message = ProductValidationMessage.IDS_SIZE_MAX)
        List<@NotNull(message = ProductValidationMessage.ID_POSITIVE) @Positive(message = ProductValidationMessage.ID_POSITIVE) Long> ids
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(productCategoryInternalUseCase.existingCategoryIds(ids)));
    }

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping("/categories")
    public ResponseEntity<Response<ProductCategoryInternalResponse>> getCategories(
        @RequestParam
        @NotEmpty(message = ProductValidationMessage.IDS_REQUIRED)
        @Size(max = MAX_IDS, message = ProductValidationMessage.IDS_SIZE_MAX)
        List<@NotNull(message = ProductValidationMessage.ID_POSITIVE) @Positive(message = ProductValidationMessage.ID_POSITIVE) Long> ids
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(productCategoryInternalUseCase.getCategories(ids)));
    }
}
