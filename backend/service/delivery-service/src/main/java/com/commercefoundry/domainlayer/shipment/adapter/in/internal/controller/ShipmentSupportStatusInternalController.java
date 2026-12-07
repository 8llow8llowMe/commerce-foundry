package com.commercefoundry.domainlayer.shipment.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentSupportStatusInternalResponse;
import com.commercefoundry.domainlayer.shipment.application.exception.ShipmentValidationMessage;
import com.commercefoundry.domainlayer.shipment.application.port.in.ShipmentSupportStatusInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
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
@RequestMapping("/internal/v1/shipments")
public class ShipmentSupportStatusInternalController {

    private final ShipmentSupportStatusInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_support-service')")
    @GetMapping("/{orderId}/support-status")
    public ResponseEntity<Response<ShipmentSupportStatusInternalResponse>> getSupportStatus(
        @PathVariable @Positive(message = ShipmentValidationMessage.ORDER_ID_FORMAT) long orderId,
        @RequestParam @Positive(message = ShipmentValidationMessage.MEMBER_ID_FORMAT) long memberId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(Response.success(useCase.getSupportStatus(orderId, memberId)));
    }
}
