package com.commercefoundry.domainlayer.product.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.StockReorderExplanationInputResponse;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderValidationMessage;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderExplanationInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/stocks/reorder-suggestions")
public class StockReorderExplanationInternalController {

    private final StockReorderExplanationInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping("/{skuId}/explanation-input")
    public ResponseEntity<Response<StockReorderExplanationInputResponse>> getExplanationInput(
        @PathVariable @Positive(message = StockReorderValidationMessage.SKU_ID_POSITIVE) long skuId,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant calculatedAt
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.getExplanationInput(skuId, calculatedAt)));
    }
}
