package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse;
import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;
import com.commercefoundry.domainlayer.order.application.port.in.OrderContributionSourceInternalUseCase;
import com.commercefoundry.shared.commerce.CurrencyCode;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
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
@RequestMapping("/internal/v1/orders/sales-lines")
public class OrderContributionSourceInternalController {

    private final OrderContributionSourceInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<OrderContributionSourceInternalResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
        @RequestParam(required = false) CurrencyCode currency,
        @RequestParam(defaultValue = "50") int size,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant afterApprovedAt,
        @RequestParam(required = false) Long afterApprovalId
    ) {
        var query = new OrderContributionSourceQuery(from, to, currency, size, afterApprovedAt, afterApprovalId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.read(query)));
    }
}
