package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderSupportShipmentStatusInternalResponse;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.application.port.in.OrderSupportShipmentStatusInternalUseCase;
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
@RequestMapping("/internal/v1/orders")
public class OrderSupportShipmentStatusInternalController {

    private final OrderSupportShipmentStatusInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_support-service')")
    @GetMapping("/{orderId}/support-shipment-status")
    public ResponseEntity<Response<OrderSupportShipmentStatusInternalResponse>> getStatus(
        @PathVariable @Positive(message = OrderValidationMessage.ORDER_ID_POSITIVE) long orderId,
        @RequestParam @Positive(message = OrderValidationMessage.MEMBER_ID_POSITIVE) long memberId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(Response.success(useCase.getStatus(orderId, memberId)));
    }
}
