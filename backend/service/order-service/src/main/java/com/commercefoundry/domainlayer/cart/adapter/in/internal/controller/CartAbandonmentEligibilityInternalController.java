package com.commercefoundry.domainlayer.cart.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.cart.adapter.in.internal.dto.request.CartAbandonmentEligibilityInternalRequest;
import com.commercefoundry.domainlayer.cart.adapter.in.internal.dto.response.CartAbandonmentEligibilityInternalResponse;
import com.commercefoundry.domainlayer.cart.application.port.in.CartAbandonmentEligibilityInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
public class CartAbandonmentEligibilityInternalController {

    private final CartAbandonmentEligibilityInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @PostMapping(path = "/internal/v1/carts/abandonment-eligibility", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Response<CartAbandonmentEligibilityInternalResponse>> check(@Valid @RequestBody CartAbandonmentEligibilityInternalRequest request) {
        var result = useCase.check(Long.parseLong(request.memberId()), UUID.fromString(request.expectedGeneration()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(result));
    }
}
