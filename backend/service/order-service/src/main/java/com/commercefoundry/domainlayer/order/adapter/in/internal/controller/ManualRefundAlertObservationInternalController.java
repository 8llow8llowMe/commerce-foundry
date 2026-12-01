package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ManualRefundAlertObservationInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.in.ManualRefundAlertObservationInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/manual-refund-reconciliations")
public class ManualRefundAlertObservationInternalController {

    private final ManualRefundAlertObservationInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping("/observation")
    public ResponseEntity<Response<ManualRefundAlertObservationInternalResponse>> observe() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.observe()));
    }
}
