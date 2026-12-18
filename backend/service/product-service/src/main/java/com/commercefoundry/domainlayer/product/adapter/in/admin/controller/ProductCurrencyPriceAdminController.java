package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductCurrencyPricesPatchRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCurrencyPricesAdminResponse;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import com.commercefoundry.domainlayer.product.application.port.in.ProductCurrencyPriceAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 어드민 추가 통화 가격 (#20 B2, {@code usd-pricing-guide.md} §7-2). 기준통화 가격은 기존 {@code PUT /pricing} · {@code PUT /skus} 가 맡는다.
 * 기능 플래그가 꺼져도 매핑은 남긴다 — 인가 스모크가 경로를 보고, 꺼짐은 409 {@code PRODUCT_PRICE_001} 로 알린다.
 * 파라미터 검증은 Spring MVC 의 메서드 검증이 한다 — 클래스에 {@code @Validated} 를 달지 않는다 ({@code coding-conventions.md} §8-2).
 */
@Tag(name = "[어드민] 상품 추가 통화 가격", description = "기준통화 밖 통화(USD 등)의 상품 판매가 · 정가 · SKU 추가금 조회와 병합 편집")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/products")
public class ProductCurrencyPriceAdminController {

    private final ProductCurrencyPriceAdminUseCase productCurrencyPriceAdminUseCase;

    @Operation(summary = "추가 통화 가격 조회", description = "가격이 등록된 추가 통화마다 판매가 · 정가와 판매 중지 · 은퇴를 포함한 전체 SKU 의 추가금을 준다. "
        + "등록하지 않은 SKU 는 registered=false · additionalPrice=null 이다(실제 0 과 다르다). 기준통화 금액은 싣지 않는다. "
        + "편집할 수 있는 통화 목록은 editableCurrencies 다. 기능이 꺼져 있으면 409 PRODUCT_PRICE_001, 없거나 삭제된 상품은 404 PRODUCT_001이다.")
    @PreAuthorize(AdminAuthority.CATALOG_READ)
    @GetMapping("/{productId}/currency-prices")
    public ResponseEntity<Response<ProductCurrencyPricesAdminResponse>> getCurrencyPrices(
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId
    ) {
        return ResponseEntity.ok(Response.success(productCurrencyPriceAdminUseCase.getCurrencyPrices(productId)));
    }

    @Operation(summary = "추가 통화 가격 병합 편집", description = "키가 없는 통화 · SKU 는 그대로 두고, 값이 null 이면 지운다. "
        + "통화 값이 null 이면 그 통화의 상품 가격과 SKU 추가금을 모두 지운다. 통화 값이 있으면 판매가 · 정가 한 쌍을 바꾸고(정가 생략 · null 은 정가 없음), "
        + "skuAdditionalAmounts 의 값은 등록 · 수정(0 은 실제 0), null 은 그 SKU 를 이 통화에서 팔지 않게 한다. 금액은 최소 화폐 단위 정수다(USD 는 센트). "
        + "유효한 요청은 바뀐 행이 없어도 상품 version 이 1 오르고, 응답은 조회와 같은 모양이다. "
        + "기능 꺼짐 409 PRODUCT_PRICE_001, 오래된 version 409 PRODUCT_010, 없거나 삭제된 상품 404 PRODUCT_001, 기준통화 편집 400 PRODUCT_PRICE_002, "
        + "이 상품의 SKU 가 아닌 아이디 400 PRODUCT_PRICE_003, 편집한 통화의 판매 SKU 0개 400 PRODUCT_PRICE_004, "
        + "정가 ≤ 판매가 · 판매중 SKU 에 추가금 0 없음 400 PRODUCT_PRICE_005, 지원하지 않는 통화 키 · 소수 금액 400 PRODUCT_100이다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_CURRENCY_PRICES_UPDATE")
    @PatchMapping("/{productId}/currency-prices")
    public ResponseEntity<Response<ProductCurrencyPricesAdminResponse>> updateCurrencyPrices(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @RequestBody @Valid ProductCurrencyPricesPatchRequest request
    ) {
        return ResponseEntity.ok(Response.success(productCurrencyPriceAdminUseCase.updateCurrencyPrices(request.toCommand(productId, member.memberId()))));
    }
}
