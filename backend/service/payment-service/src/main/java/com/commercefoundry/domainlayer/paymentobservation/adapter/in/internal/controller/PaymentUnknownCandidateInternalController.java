package com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentUnknownCandidateResponse;
import com.commercefoundry.domainlayer.paymentobservation.application.port.in.PaymentUnknownCandidateInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** operations-service 가 결과 미확정 결제 후보를 읽는다 (#224, 읽기 전용). 오래됐는지 · 누구에게 알릴지는 호출자가 정한다. */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/payment-observations")
public class PaymentUnknownCandidateInternalController {

    private final PaymentUnknownCandidateInternalUseCase useCase;

    @GetMapping("/unknown-candidates")
    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    public ResponseEntity<Response<PaymentUnknownCandidateResponse>> findUnknownCandidates(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fromInclusive,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant cutoffExclusive,
        @RequestParam int limit,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant afterApprovalStartedAt,
        @RequestParam(required = false) Long afterPaymentId,
        @RequestParam Map<String, String> requestParameters
    ) {
        boolean emptyCursorParameter = (afterApprovalStartedAt == null && requestParameters.containsKey("afterApprovalStartedAt"))
            || (afterPaymentId == null && requestParameters.containsKey("afterPaymentId"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.findUnknownCandidates(fromInclusive, cutoffExclusive, limit, afterApprovalStartedAt, afterPaymentId,
                emptyCursorParameter)));
    }
}
