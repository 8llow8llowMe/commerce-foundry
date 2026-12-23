package com.commercefoundry.domainlayer.product.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.request.ProductDetailImageReplacementRequest;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageReplacementInternalResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageSourcesInternalResponse;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import com.commercefoundry.domainlayer.product.application.port.in.ProductDetailImageInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 등록된 상품 본문의 외부 이미지 출처 조회와 승인된 관리 이미지로의 교체 (#678, {@code migration-guide.md} D5). operations-service 만 호출한다.
 * 기능 플래그가 꺼져도 매핑은 남긴다 — 인가 스모크가 경로를 보고, 꺼짐은 409 {@code PRODUCT_DETAIL_IMAGE_001} 로 알린다.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/products/{productId}")
public class ProductDetailImageInternalController {

    private final ProductDetailImageInternalUseCase productDetailImageInternalUseCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping("/detail-image-sources")
    public ResponseEntity<Response<ProductDetailImageSourcesInternalResponse>> getSources(
        @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(productDetailImageInternalUseCase.getSources(productId)));
    }

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @PostMapping("/detail-image-replacement")
    public ResponseEntity<Response<ProductDetailImageReplacementInternalResponse>> replace(
        @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @Valid @RequestBody ProductDetailImageReplacementRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(productDetailImageInternalUseCase.replace(request.toCommand(productId))));
    }
}
