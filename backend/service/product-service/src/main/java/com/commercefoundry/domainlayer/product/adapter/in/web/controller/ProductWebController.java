package com.commercefoundry.domainlayer.product.adapter.in.web.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductDetailResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductListItemResponse;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.in.ProductWebUseCase;
import com.commercefoundry.persistence.dto.SliceResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import org.springframework.context.i18n.LocaleContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 고객 상품 조회. 파라미터 검증은 Spring MVC 의 메서드 검증(제약 애노테이션이 붙은 파라미터)이 한다 — 클래스에 {@code @Validated} 를 달지 않는다
 * ({@code coding-conventions.md} §8-2). 달면 AOP 검증으로 바뀌어 {@code ConstraintViolationException} 이 나고 봉투 없는 500 이 된다.
 */
@Tag(name = "상품", description = "스토어프론트 상품 목록 · 상세")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/products")
public class ProductWebController {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_KEYWORD_LENGTH = 100;

    private final ProductWebUseCase productWebUseCase;

    @Operation(
        summary = "상품 목록 조회",
        description = "숨긴 상품은 빠지고 판매 종료 상품은 포함한다(saleStatus 로 뱃지). 카테고리 조건은 하위 카테고리를 포함하며 없는 카테고리면 빈 목록이다. "
            + "keyword 는 상품명 검색어로 국문명 또는 영문명 부분 일치(대소문자 무시)이고, 앞뒤 공백을 빼고 비면 조건 없음이다. "
            + "전체 건수를 세지 않는 Slice 다. hoverImage 는 정지 이미지 정렬의 두 번째이고 1장 이하면 null 이다. 로그인 없이 호출할 수 있다. "
            + "currency 를 보내면 그 통화로 파는 상품만(같은 통화 상세가 404 가 아닌 상품) 그 통화 가격으로 답하고, 가격 정렬도 그 통화 기본 판매가다. "
            + "고를 수 없는 통화는 400(PRODUCT_009)이다. 명시 통화는 조회 전용이며 구매 통화를 바꾸지 않는다."
    )
    @PreAuthorize("permitAll()")
    @GetMapping
    public ResponseEntity<Response<SliceResponse<ProductListItemResponse>>> searchProducts(
        @Parameter(description = "상품명 검색어 — 국문명 또는 영문명 부분 일치, 대소문자 무시, 앞뒤 공백 제거 후 비면 조건 없음 (100자 이하)")
        @RequestParam(required = false) @Size(max = MAX_KEYWORD_LENGTH, message = ProductValidationMessage.PRODUCT_KEYWORD_SIZE_MAX) String keyword,
        @Parameter(description = "카테고리 아이디 — 하위 카테고리 포함. 없으면 전체") @RequestParam(required = false) Long categoryId,
        @Parameter(description = "정렬 — NEWEST(최신순, 기본) · PRICE_ASC(낮은 가격순) · PRICE_DESC(높은 가격순). 같은 값끼리는 최신순")
        @RequestParam(defaultValue = "NEWEST") ProductSortType sortType,
        @Parameter(description = "페이지 (0부터)") @RequestParam(defaultValue = "0") @PositiveOrZero(message = ProductValidationMessage.PAGE_MIN) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = ProductValidationMessage.SIZE_RANGE) @Max(value = MAX_PAGE_SIZE, message = ProductValidationMessage.SIZE_RANGE) int size,
        @Parameter(description = "가격 통화 — 스토어가 허용한 통화 코드(대문자, 예: USD). 생략하면 상품마다 기준통화로 지금 응답 그대로다", example = "USD")
        @RequestParam(required = false) String currency,
        @RequestHeader(value = "Accept-Language", required = false) String acceptLanguage
    ) {
        LocaleContext previous = LocaleContextHolder.getLocaleContext();
        if (acceptLanguage == null || acceptLanguage.isBlank()) {
            LocaleContextHolder.setLocale(Locale.KOREAN);
        }
        try {
            return ResponseEntity.ok().varyBy("Accept-Language")
                .body(Response.success(productWebUseCase.searchProducts(keyword, categoryId, sortType, page, size, currency)));
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    @Operation(
        summary = "상품 상세 조회",
        description = "없거나 숨긴 상품은 404(PRODUCT_001)다. 판매 종료 상품은 200 이고 saleStatus 가 STOP_SELLING 이다. 로그인 없이 호출할 수 있다. "
            + "currency 를 보내면 그 통화 가격으로 답한다(언어와 독립). 고를 수 없는 통화는 400(PRODUCT_009), 그 통화 가격이 없는 상품은 404(PRODUCT_001)이고, "
            + "그 통화로 팔지 않는 SKU 는 salePrice · additionalPrice 가 null · soldInCurrency=false 다. 명시 통화는 조회 전용이며 구매 통화를 바꾸지 않는다."
    )
    @PreAuthorize("permitAll()")
    @GetMapping("/{productId}")
    public ResponseEntity<Response<ProductDetailResponse>> getProduct(
        @Parameter(description = "상품 아이디") @PathVariable long productId,
        @Parameter(description = "가격 통화 — 스토어가 허용한 통화 코드(대문자, 예: USD). 생략하면 상품 기준통화로 지금 응답 그대로다", example = "USD")
        @RequestParam(required = false) String currency,
        @RequestHeader(value = "Accept-Language", required = false) String acceptLanguage
    ) {
        LocaleContext previous = LocaleContextHolder.getLocaleContext();
        if (acceptLanguage == null || acceptLanguage.isBlank()) {
            LocaleContextHolder.setLocale(Locale.KOREAN);
        }
        try {
            return ResponseEntity.ok().varyBy("Accept-Language").body(Response.success(productWebUseCase.getProduct(productId, currency)));
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }
}
