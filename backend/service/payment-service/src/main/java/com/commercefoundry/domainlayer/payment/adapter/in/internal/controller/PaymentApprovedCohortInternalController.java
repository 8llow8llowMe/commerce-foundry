package com.commercefoundry.domainlayer.payment.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.PaymentApprovedCohortResponse;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentApprovedCohortInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** operations-service가 결제 원장의 정상 승인 참조를 500건씩 이어 읽는다. 페이지마다 읽기 시점은 독립이다. */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/payments/approved-cohort")
public class PaymentApprovedCohortInternalController {

    private final PaymentApprovedCohortInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<PaymentApprovedCohortResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) List<Instant> from,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) List<Instant> to,
        @RequestParam(name = "currency", required = false) List<String> currencies,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) List<Instant> afterApprovedAt,
        @RequestParam(required = false) List<Long> afterPaymentId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.read(from, to, currencies, afterApprovedAt, afterPaymentId)));
    }
}
