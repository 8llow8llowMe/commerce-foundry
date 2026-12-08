package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.request.OrderContributionObservationRequestReader;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionObservationInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.in.OrderContributionSourceInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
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
public class OrderContributionObservationInternalController {

    private final OrderContributionSourceInternalUseCase useCase;
    private final OrderContributionObservationRequestReader requestReader;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @PostMapping(path = "/internal/v1/orders/contribution-cohort-observations/query", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Response<OrderContributionObservationInternalResponse>> observe(@RequestBody byte[] body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.observe(requestReader.read(body))));
    }
}
