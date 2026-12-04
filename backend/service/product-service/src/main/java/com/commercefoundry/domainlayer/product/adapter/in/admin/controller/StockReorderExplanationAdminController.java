package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.StockReorderExplanationRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.StockReorderExplanationResponse;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderExplanationAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 재주문 설명", description = "저장된 재주문 추천의 설명 작업 등록")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
public class StockReorderExplanationAdminController {

    static final String PATH = "/api/v1/admin/stocks/reorder-suggestions/explanations";

    private final StockReorderExplanationAdminUseCase useCase;

    @Operation(summary = "재주문 추천 설명 요청",
        description = "SKU와 계산 시각으로 설명 작업을 등록해 202와 문자열 작업 아이디를 반환합니다. 같은 운영자·세대 요청은 기존 작업 아이디를 반환합니다.")
    @PreAuthorize(AdminAuthority.INVENTORY_MANAGE + " and " + AdminAuthority.INVENTORY_READ)
    @AdminAudited(action = "STOCK_REORDER_EXPLANATION_REQUEST")
    @PostMapping(PATH)
    public ResponseEntity<Response<StockReorderExplanationResponse>> request(
        @AuthenticationPrincipal MemberPrincipal member,
        @Valid @RequestBody StockReorderExplanationRequest request
    ) {
        var receipt = useCase.request(Long.parseLong(request.skuId()), Instant.parse(request.calculatedAt()), member.memberId());
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(Response.success(receipt));
    }
}
