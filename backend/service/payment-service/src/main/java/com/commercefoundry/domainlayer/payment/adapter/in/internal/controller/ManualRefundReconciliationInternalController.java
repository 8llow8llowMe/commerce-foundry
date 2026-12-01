package com.commercefoundry.domainlayer.payment.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.ManualRefundReconciliationResponse;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentValidationMessage;
import com.commercefoundry.domainlayer.payment.application.port.in.ManualRefundReconciliationInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/manual-refund-reconciliations")
public class ManualRefundReconciliationInternalController {

    private final ManualRefundReconciliationInternalUseCase useCase;

    @GetMapping("/candidates")
    @PreAuthorize("hasAuthority('SERVICE_order-service')")
    public ResponseEntity<Response<ManualRefundReconciliationResponse>> candidates(
        @RequestParam(defaultValue = "0") @PositiveOrZero(message = PaymentValidationMessage.MANUAL_REFUND_AFTER_INVALID) long afterClaimId,
        @RequestParam(required = false) @PositiveOrZero(message = PaymentValidationMessage.MANUAL_REFUND_UPPER_INVALID) Long upperClaimId,
        @RequestParam(defaultValue = "100") @Min(value = 1, message = PaymentValidationMessage.SIZE_RANGE)
        @Max(value = 100, message = PaymentValidationMessage.SIZE_RANGE) int size
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.candidates(afterClaimId, upperClaimId, size)));
    }
}
