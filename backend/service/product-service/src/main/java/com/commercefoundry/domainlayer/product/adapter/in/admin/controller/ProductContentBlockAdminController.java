package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductContentBlocksUpdateRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductContentBlocksAdminResponse;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import com.commercefoundry.domainlayer.product.application.port.in.ProductContentBlockAdminUseCase;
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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 어드민 상품 상세 콘텐츠 블록 (#810). 조회는 {@code GET /api/v1/admin/products/{productId}} 의 {@code contentBlocks} 가 맡고 여기는 전체 교체만 둔다.
 * 파라미터 검증은 Spring MVC 의 메서드 검증이 한다 — 클래스에 {@code @Validated} 를 달지 않는다 ({@code coding-conventions.md} §8-2).
 */
@Tag(name = "[어드민] 상품 상세 콘텐츠 블록", description = "제작 공정 · 소재 · 체형별 착용 정보 블록 전체 교체")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/products")
public class ProductContentBlockAdminController {

    private final ProductContentBlockAdminUseCase productContentBlockAdminUseCase;

    @Operation(summary = "상품 상세 콘텐츠 블록 전체 교체", description = "제작 공정(CRAFT) · 소재(MATERIAL) · 체형별 착용 정보(FIT) 블록을 0~10개 한 번에 바꾼다. "
        + "배열 순서가 노출 순서이고 빈 배열은 블록을 모두 지운다. 블록 아이디는 교체마다 다시 발급하고 상품 version 이 1 오른다. "
        + "본문 HTML 은 상품 설명과 같은 허용 목록으로 정제해 저장하며 바뀌었으면 응답 sanitized 가 true 다. "
        + "블록 이미지는 이 상품의 갤러리 이미지 아이디만 고를 수 있다(400 PRODUCT_006). FIT 블록에는 착용 정보(fit)가 필수이고 다른 유형에는 보낼 수 없다(400 PRODUCT_005). "
        + "오래된 version 은 409 PRODUCT_010, 없거나 삭제된 상품은 404 PRODUCT_001이다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_CONTENT_BLOCKS_REPLACE")
    @PutMapping("/{productId}/content-blocks")
    public ResponseEntity<Response<ProductContentBlocksAdminResponse>> replaceContentBlocks(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @RequestBody @Valid ProductContentBlocksUpdateRequest request
    ) {
        return ResponseEntity.ok(Response.success(productContentBlockAdminUseCase.replaceContentBlocks(request.toCommand(productId, member.memberId()))));
    }
}
