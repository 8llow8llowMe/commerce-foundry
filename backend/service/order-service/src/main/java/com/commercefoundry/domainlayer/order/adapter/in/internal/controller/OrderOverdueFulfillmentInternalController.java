package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderOverdueFulfillmentInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.in.OrderOverdueFulfillmentInternalUseCase;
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

/** 출고 미반영 후보의 주문 원천 조회 (#224). 송장과 실제 출고는 별도 근거로 확인한다. */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/orders/overdue-fulfillment-candidates")
public class OrderOverdueFulfillmentInternalController {

    private final OrderOverdueFulfillmentInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<OrderOverdueFulfillmentInternalResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fromInclusive,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant cutoffExclusive,
        @RequestParam int limit
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.read(fromInclusive, cutoffExclusive, limit)));
    }
}
