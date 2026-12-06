package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.SkuReorderSettingRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ReorderSuggestionListResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.SkuReorderSettingResponse;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderValidationMessage;
import com.commercefoundry.domainlayer.product.application.model.ReorderSuggestionStatusFilter;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderSuggestionAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 재주문 설정 · 추천", description = "SKU별 납기 · 입고 예정 수량 입력과 재주문 추천 목록. 자동 발주는 하지 않는다")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/stocks")
public class StockReorderAdminController {

    private final StockReorderAdminUseCase useCase;
    private final StockReorderSuggestionAdminUseCase suggestionUseCase;

    @Operation(summary = "재주문 추천 목록",
        description = "정기 계산해 둔 추천을 읽는다(조회할 때 다시 계산하지 않음). 지금 주문 필요 → 납기 입력 필요 → 재고 충분 → 최근 판매 없음, "
            + "같은 상태는 버틸 일수가 짧은 순. 현재 세대의 본인 완료 설명이 있으면 표시한다. 계산 전이면 calculatedAt=null · stale=true · 빈 목록.")
    @PreAuthorize(AdminAuthority.INVENTORY_READ)
    @GetMapping("/reorder-suggestions")
    public ResponseEntity<Response<ReorderSuggestionListResponse>> getSuggestions(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "추천 상태로 거르기 (REORDER_NOW / LEAD_TIME_MISSING / SUFFICIENT / NO_RECENT_SALES). 비우면 전체")
        @RequestParam(required = false) ReorderSuggestionStatusFilter status,
        @Parameter(description = "페이지 (0부터)") @RequestParam(defaultValue = "0") @PositiveOrZero(message = StockReorderValidationMessage.PAGE_NON_NEGATIVE) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = StockReorderValidationMessage.SIZE_RANGE) @Max(value = 100, message = StockReorderValidationMessage.SIZE_RANGE) int size
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(suggestionUseCase.getSuggestions(status, page, size, member.memberId())));
    }

    @Operation(summary = "SKU 재주문 설정 조회", description = "미설정은 configured=false. 없는 SKU·삭제 상품은 404(STOCK_REORDER_001).")
    @PreAuthorize(AdminAuthority.INVENTORY_READ)
    @GetMapping("/{skuId}/reorder-setting")
    public ResponseEntity<Response<SkuReorderSettingResponse>> getSetting(
        @Parameter(description = "SKU 아이디") @PathVariable @Positive(message = StockReorderValidationMessage.SKU_ID_POSITIVE) long skuId
    ) {
        return ResponseEntity.ok(Response.success(useCase.getSetting(skuId)));
    }

    @Operation(summary = "SKU 재주문 설정 저장",
        description = "납기(1~365일)와 입고 예정 수량(0 이상) 중 하나 이상. 보낸 값으로 전체를 바꾸고 재고는 변경하지 않는다. "
            + "둘 다 비우면 400(STOCK_REORDER_003), 없는 SKU·삭제 상품은 404(STOCK_REORDER_001), 잠금 경합은 409(STOCK_REORDER_002).")
    @PreAuthorize(AdminAuthority.INVENTORY_MANAGE)
    @PutMapping("/{skuId}/reorder-setting")
    @AdminAudited(action = "STOCK_REORDER_SETTING_SET")
    public ResponseEntity<Response<SkuReorderSettingResponse>> setSetting(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "SKU 아이디") @PathVariable @Positive(message = StockReorderValidationMessage.SKU_ID_POSITIVE) long skuId,
        @RequestBody @Valid SkuReorderSettingRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.setSetting(skuId, request.leadTimeDays(), request.incomingQuantity(), member.memberId())));
    }

    @Operation(summary = "SKU 재주문 설정 삭제", description = "미설정도 성공한다. 없는 SKU·삭제 상품은 404(STOCK_REORDER_001), 잠금 경합은 409(STOCK_REORDER_002).")
    @PreAuthorize(AdminAuthority.INVENTORY_MANAGE)
    @DeleteMapping("/{skuId}/reorder-setting")
    @AdminAudited(action = "STOCK_REORDER_SETTING_CLEAR")
    public ResponseEntity<Response<Void>> clearSetting(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "SKU 아이디") @PathVariable @Positive(message = StockReorderValidationMessage.SKU_ID_POSITIVE) long skuId
    ) {
        useCase.clearSetting(skuId, member.memberId());
        return ResponseEntity.ok(Response.success(null));
    }
}
