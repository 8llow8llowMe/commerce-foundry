package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductDraftApplyRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductDraftApplyToProductRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCreateAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductHeaderUpdateAdminResponse;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import com.commercefoundry.domainlayer.product.application.port.in.ProductAdminUseCase;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 상품 초안 적용 (#359 C2). 경로는 초안 자원 아래지만 상품을 만드는 쓰기라 product 컨텍스트가 받는다 — 상품 등록 명령 · 검증 · 트랜잭션을 그대로 쓰려면
 * 상품 컨텍스트 안이어야 한다({@code architecture-guide.md} §3 컨텍스트 간 의존 — product → productdraft 한 방향).
 */
@Tag(name = "[어드민] AI 상품 초안", description = "사진과 운영자 입력으로 상품 문구 초안을 만들고, 검토한 값만 상품 등록에 적용한다")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/product-drafts")
public class ProductDraftApplyAdminController {

    private final ProductAdminUseCase productAdminUseCase;

    @Operation(
        summary = "초안을 상품으로 적용",
        description = "검토 대기(READY) 초안을 운영자가 검토한 값으로 새 상품으로 만든다(200, 응답은 상품 등록과 같은 모양). 상품 등록과 같은 검증을 거치며 "
            + "상품은 product 의 판매 상태 · 노출 값 그대로 만들어진다. 초안 이미지는 그 순서 · 유형으로 붙고 imageAltTexts 는 이미지마다 하나다(새 업로드는 받지 않는다). "
            + "result.unconfirmedFacts 의 속성은 모두 confirmedFacts 로 확인해야 한다(아니면 400 PRODUCT_DRAFT_062). 사이즈표는 적용하지 않는다(사이즈표 AI 초안 경로를 쓴다). "
            + "본문 generationNo 는 화면에서 검토한 초안 회차(필수, 1~3)다. 현재 회차와 다르면 409(PRODUCT_DRAFT_064)이며 상품을 만들지 않는다. "
            + "같은 회차와 같은 검토 값으로 재시도하면 같은 상품을 돌려주고, 같은 회차의 다른 검토 값이면 409(PRODUCT_DRAFT_061)다. "
            + "검토 대기가 아니면 409(PRODUCT_DRAFT_060), 보관 기간이 지났으면 "
            + "409(PRODUCT_DRAFT_022), 다른 변경과 겹치면 409(PRODUCT_DRAFT_025), 초안 이미지가 바뀌었으면 409(PRODUCT_015 — 새 초안을 만든다), "
            + "대체 텍스트 수가 다르면 400(PRODUCT_DRAFT_063), AI 기능이 꺼져 있으면 400(PRODUCT_DRAFT_050)이다. 등록 검증 오류는 상품 등록과 같다(PRODUCT_012 · 013 · 014 · 016 · 045 등)."
    )
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_DRAFT_APPLY")
    @PostMapping("/{draftId}/apply")
    public ResponseEntity<Response<ProductCreateAdminResponse>> apply(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "초안 아이디") @PathVariable @Positive(message = ProductValidationMessage.DRAFT_APPLY_INVALID) long draftId,
        @RequestBody @Valid ProductDraftApplyRequest request
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.applyDraft(request.toCommand(draftId, member.memberId()))));
    }

    @Operation(
        summary = "초안을 기존 상품에 적용",
        description = "검토 대기(READY) 초안을 운영자가 검토한 국문 상품명 · 요약 · 상세설명으로 이미 등록된 상품에 덮어쓴다(200, 응답은 상품 기본 정보 수정과 같은 모양). "
            + "판매 상태 · 공개 여부 · 영문 문구 · 가격 · 재고 · 옵션 · 카테고리 · 이미지는 바꾸지 않는다. version 은 운영자가 보고 있던 상품 버전이고, 그 사이 상품이 바뀌었으면 "
            + "409(PRODUCT_010)이며 초안도 검토 대기로 남는다. result.unconfirmedFacts 의 속성은 모두 confirmedFacts 로 확인해야 한다(아니면 400 PRODUCT_DRAFT_062). "
            + "같은 본문을 다시 보내면 상품을 다시 바꾸지 않고 지금 상품을 돌려주며, 다른 상품 · 다른 본문이거나 이미 새 상품으로 적용한 초안이면 409(PRODUCT_DRAFT_061)다. "
            + "검토 대기가 아니면 409(PRODUCT_DRAFT_060), 보관 기간이 지났으면 409(PRODUCT_DRAFT_022), 다른 변경과 겹치면 409(PRODUCT_DRAFT_025), "
            + "상품이 없으면 404(PRODUCT_001), AI 기능이 꺼져 있으면 400(PRODUCT_DRAFT_050)이다."
    )
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_DRAFT_APPLY_TO_PRODUCT")
    @PostMapping("/{draftId}/apply-to-product")
    public ResponseEntity<Response<ProductHeaderUpdateAdminResponse>> applyToProduct(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "초안 아이디") @PathVariable @Positive(message = ProductValidationMessage.DRAFT_APPLY_INVALID) long draftId,
        @RequestBody @Valid ProductDraftApplyToProductRequest request
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.applyDraftToProduct(request.toCommand(draftId, member.memberId()))));
    }
}
