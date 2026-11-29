package com.commercefoundry.domainlayer.product.adapter.in.web.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.RestockAlertListResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.RestockAlertResponse;
import com.commercefoundry.domainlayer.product.application.exception.RestockAlertValidationMessage;
import com.commercefoundry.domainlayer.product.application.port.in.RestockAlertWebUseCase;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "재입고 알림", description = "품절 옵션의 재입고 알림 신청 · 취소 (로그인 고객). 신청만 저장하며 알림 발송은 수신 동의에 따라 별도로 처리한다")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/products/{productId}/restock-alerts")
public class RestockAlertWebController {

    private final RestockAlertWebUseCase useCase;

    @Operation(summary = "재입고 알림 신청",
        description = "같은 옵션을 다시 신청해도 처음 신청이 그대로 돌아온다. 숨김 · 없는 상품 404(RESTOCK_ALERT_001), 이 상품에 없는 옵션 404(002), "
            + "판매 종료 409(003), 품절이 아닌 옵션 409(004), 회원당 100개 초과 409(005).")
    @PreAuthorize("hasRole('CUSTOMER')")
    @PutMapping("/{skuId}")
    public ResponseEntity<Response<RestockAlertResponse>> subscribe(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = RestockAlertValidationMessage.PRODUCT_ID_POSITIVE) long productId,
        @Parameter(description = "SKU 아이디") @PathVariable @Positive(message = RestockAlertValidationMessage.SKU_ID_POSITIVE) long skuId
    ) {
        return ResponseEntity.ok(Response.success(useCase.subscribe(member.memberId(), productId, skuId)));
    }

    @Operation(summary = "재입고 알림 취소", description = "내 신청만 지운다. 신청이 없어도 200 이다.")
    @PreAuthorize("hasRole('CUSTOMER')")
    @DeleteMapping("/{skuId}")
    public ResponseEntity<Response<Void>> cancel(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = RestockAlertValidationMessage.PRODUCT_ID_POSITIVE) long productId,
        @Parameter(description = "SKU 아이디") @PathVariable @Positive(message = RestockAlertValidationMessage.SKU_ID_POSITIVE) long skuId
    ) {
        useCase.cancel(member.memberId(), productId, skuId);
        return ResponseEntity.ok(Response.success(null));
    }

    @Operation(summary = "이 상품의 내 재입고 알림 신청", description = "상품 상세에서 옵션별 신청 상태를 보여 줄 때 쓴다. 없으면 빈 배열.")
    @PreAuthorize("hasRole('CUSTOMER')")
    @GetMapping
    public ResponseEntity<Response<RestockAlertListResponse>> getSubscriptions(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = RestockAlertValidationMessage.PRODUCT_ID_POSITIVE) long productId
    ) {
        return ResponseEntity.ok(Response.success(useCase.getSubscriptions(member.memberId(), productId)));
    }
}
